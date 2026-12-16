package com.cma.nodegateway.infra;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.nodegateway.domain.NodeCertificateAuthority;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.ExtendedKeyUsage;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.openssl.PEMKeyPair;
import org.bouncycastle.openssl.PEMParser;
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter;
import org.bouncycastle.openssl.jcajce.JcaPEMWriter;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.operator.jcajce.JcaContentVerifierProviderBuilder;
import org.bouncycastle.pkcs.PKCS10CertificationRequest;
import org.bouncycastle.pkcs.jcajce.JcaPKCS10CertificationRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.security.auth.x500.X500Principal;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.io.StringWriter;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Security;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.RSAKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;

/**
 * 内置 CA 的 BouncyCastle 实现（T1-08，架构 7.3）。
 * 节点提交 CSR，私钥不离开节点；签发的证书 CN 为节点标识，有效期 1 年，仅用于客户端认证。
 */
@Component
public class BouncyCastleNodeCertificateAuthority implements NodeCertificateAuthority {

    private static final Logger log = LoggerFactory.getLogger(BouncyCastleNodeCertificateAuthority.class);

    private static final String PROVIDER = BouncyCastleProvider.PROVIDER_NAME;
    private static final String CA_SUBJECT = "CN=CMA Node CA,O=Cloud Migration Assistant";
    private static final Duration CLOCK_SKEW = Duration.ofMinutes(5);
    private static final int SERIAL_BYTES = 16;

    static {
        if (Security.getProvider(PROVIDER) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    private final X509Certificate caCertificate;
    private final PrivateKey caPrivateKey;
    private final String caCertificatePem;

    public BouncyCastleNodeCertificateAuthority(NodeCertificateAuthorityProperties properties) {
        try {
            if (properties.configured()) {
                this.caCertificate = readCertificate(properties.certificatePath());
                this.caPrivateKey = readPrivateKey(properties.privateKeyPath());
                log.info("loaded node CA from {} (subject {})", properties.certificatePath(), caSubject());
            } else if (properties.autoGenerate()) {
                KeyPair keyPair = generateKeyPair();
                Instant now = Instant.now();
                this.caCertificate = selfSign(keyPair, now);
                this.caPrivateKey = keyPair.getPrivate();
                persist(properties.directoryPath(), keyPair, this.caCertificate);
                log.warn("generated a new node CA in {} (subject {}); back up the private key before production use",
                        properties.directoryPath().toAbsolutePath(), caSubject());
            } else {
                throw new IllegalStateException("cma.node-gateway.ca.certificate and private-key are required"
                        + " when auto-generate is disabled");
            }
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("failed to initialise node CA: " + e.getMessage(), e);
        }
        // 启动即校验 CA 私钥类型，避免配错密钥类型时到签发节点证书才失败
        signatureAlgorithm(caPrivateKey);
        this.caCertificatePem = toPem(this.caCertificate);
    }

    @Override
    public IssuedCertificate sign(String csrPem, String commonName, Instant now) {
        PKCS10CertificationRequest csr = readCsr(csrPem);
        verifyCsrSignature(csr);
        PublicKey publicKey = publicKeyOf(csr);
        Instant notBefore = now.minus(CLOCK_SKEW);
        Instant notAfter = now.plus(CERTIFICATE_TTL);
        BigInteger serial = new BigInteger(1, randomBytes());
        try {
            // 发行者必须用 CA 证书主题的原始 DER，不能经字符串往返：
            // new X500Principal(caCertificate.getSubjectX500Principal().getName()) 会把 UTF8String 重新编码成
            // PrintableString，导致签发证书的 RawIssuer 与 CA 的 RawSubject 字节不一致。
            // 节点侧（Go）只发送 RawIssuer 与服务端 acceptable CAs 字节匹配的客户端证书，编码不一致时
            // 节点不会发送证书，服务端返回 tls: certificate required。显式配置 openssl 生成的 CA 必然命中。
            JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
                    caSubjectName(), serial, Date.from(notBefore), Date.from(notAfter),
                    X500Name.getInstance(new X500Principal("CN=" + commonName).getEncoded()), publicKey);
            builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(false));
            builder.addExtension(Extension.keyUsage, true,
                    new KeyUsage(KeyUsage.digitalSignature | KeyUsage.keyEncipherment));
            builder.addExtension(Extension.extendedKeyUsage, false,
                    new ExtendedKeyUsage(KeyPurposeId.id_kp_clientAuth));
            builder.addExtension(Extension.subjectAlternativeName, false, new GeneralNames(
                    new GeneralName(GeneralName.uniformResourceIdentifier, "urn:cma:node:" + commonName)));
            ContentSigner signer = new JcaContentSignerBuilder(signatureAlgorithm(caPrivateKey))
                    .setProvider(PROVIDER).build(caPrivateKey);
            X509Certificate certificate = new JcaX509CertificateConverter().setProvider(PROVIDER)
                    .getCertificate(builder.build(signer));
            return new IssuedCertificate(toPem(certificate), serial.toString(16), notAfter);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.error("failed to sign node certificate for {}", commonName, e);
            throw new BizException(ErrorCode.INTERNAL_ERROR, "证书签发失败");
        }
    }

    @Override
    public String caCertificatePem() {
        return caCertificatePem;
    }

    private static PKCS10CertificationRequest readCsr(String csrPem) {
        if (csrPem == null || csrPem.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "缺少证书签名请求");
        }
        try (Reader reader = new StringReader(csrPem); PEMParser parser = new PEMParser(reader)) {
            Object parsed = parser.readObject();
            if (!(parsed instanceof PKCS10CertificationRequest csr)) {
                throw new BizException(ErrorCode.BAD_REQUEST, "证书签名请求格式非法");
            }
            return csr;
        } catch (IOException e) {
            throw new BizException(ErrorCode.BAD_REQUEST, "证书签名请求格式非法");
        }
    }

    private static void verifyCsrSignature(PKCS10CertificationRequest csr) {
        try {
            if (!csr.isSignatureValid(new JcaContentVerifierProviderBuilder().setProvider(PROVIDER)
                    .build(csr.getSubjectPublicKeyInfo()))) {
                throw new BizException(ErrorCode.BAD_REQUEST, "证书签名请求签名无效");
            }
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.BAD_REQUEST, "证书签名请求签名无效");
        }
    }

    private static PublicKey publicKeyOf(PKCS10CertificationRequest csr) {
        try {
            return new JcaPKCS10CertificationRequest(csr).getPublicKey();
        } catch (Exception e) {
            throw new BizException(ErrorCode.BAD_REQUEST, "证书签名请求公钥无效");
        }
    }

    private static KeyPair generateKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC", PROVIDER);
        generator.initialize(new ECGenParameterSpec("secp256r1"), new SecureRandom());
        return generator.generateKeyPair();
    }

    private static X509Certificate selfSign(KeyPair keyPair, Instant now) throws Exception {
        Instant notBefore = now.minus(CLOCK_SKEW);
        Instant notAfter = now.plus(Duration.ofDays(3650));
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(new X500Principal(CA_SUBJECT),
                new BigInteger(1, randomBytes()), Date.from(notBefore), Date.from(notAfter),
                new X500Principal(CA_SUBJECT), keyPair.getPublic());
        builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(0));
        builder.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.keyCertSign | KeyUsage.cRLSign));
        ContentSigner signer = new JcaContentSignerBuilder(signatureAlgorithm(keyPair.getPrivate()))
                .setProvider(PROVIDER).build(keyPair.getPrivate());
        return new JcaX509CertificateConverter().setProvider(PROVIDER).getCertificate(builder.build(signer));
    }

    private static void persist(Path directory, KeyPair keyPair, X509Certificate certificate) throws IOException {
        Files.createDirectories(directory);
        writePem(directory.resolve("ca.crt"), certificate);
        writePem(directory.resolve("ca.key"), keyPair);
        try {
            Files.setPosixFilePermissions(directory.resolve("ca.key"),
                    java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException | IOException ignored) {
            log.warn("could not restrict permissions of {}", directory.resolve("ca.key"));
        }
    }

    private static void writePem(Path path, Object object) throws IOException {
        StringWriter buffer = new StringWriter();
        try (JcaPEMWriter writer = new JcaPEMWriter(buffer)) {
            writer.writeObject(object);
        }
        Files.writeString(path, buffer.toString(), StandardCharsets.UTF_8);
    }

    private static X509Certificate readCertificate(Path path) throws Exception {
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8); PEMParser parser =
                new PEMParser(reader)) {
            Object parsed = parser.readObject();
            if (!(parsed instanceof X509CertificateHolder holder)) {
                throw new IllegalStateException("not a certificate: " + path);
            }
            return new JcaX509CertificateConverter().setProvider(PROVIDER).getCertificate(holder);
        }
    }

    private static PrivateKey readPrivateKey(Path path) throws Exception {
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8); PEMParser parser =
                new PEMParser(reader)) {
            Object parsed = parser.readObject();
            JcaPEMKeyConverter converter = new JcaPEMKeyConverter().setProvider(PROVIDER);
            if (parsed instanceof PEMKeyPair pair) {
                return converter.getKeyPair(pair).getPrivate();
            }
            if (parsed instanceof org.bouncycastle.asn1.pkcs.PrivateKeyInfo info) {
                return converter.getPrivateKey(info);
            }
            throw new IllegalStateException("not a private key: " + path);
        }
    }

    private static String signatureAlgorithm(PrivateKey key) {
        // 不能只比较 getAlgorithm()：显式加载的 EC 私钥经 JcaPEMKeyConverter 读回后 algorithm 为 "ECDSA"，
        // 按名称判断会误选 RSA 签名算法并抛 InvalidKeyException。以密钥接口为准。
        if (key instanceof ECPrivateKey) {
            return "SHA256withECDSA";
        }
        if (key instanceof RSAKey) {
            return "SHA256withRSA";
        }
        throw new IllegalStateException("unsupported node CA private key type: " + key.getAlgorithm());
    }

    private static String toPem(Object object) {
        try {
            StringWriter buffer = new StringWriter();
            try (JcaPEMWriter writer = new JcaPEMWriter(buffer)) {
                writer.writeObject(object);
            }
            return buffer.toString();
        } catch (IOException e) {
            throw new IllegalStateException("failed to encode PEM", e);
        }
    }

    private static byte[] randomBytes() {
        byte[] bytes = new byte[SERIAL_BYTES];
        new SecureRandom().nextBytes(bytes);
        bytes[0] = (byte) (bytes[0] & 0x7F);
        return bytes;
    }

    /** CA 主体名（RFC 2253 形式），供启动日志与文档核对 */
    public String caSubject() {
        return caCertificate.getSubjectX500Principal().getName();
    }

    /**
     * CA 证书主题的原始 DER 形式。不能用 {@code new X500Name(getSubjectX500Principal().getName())}：
     * 字符串往返会把 UTF8String 重新编码成 PrintableString。
     */
    private X500Name caSubjectName() {
        return X500Name.getInstance(caCertificate.getSubjectX500Principal().getEncoded());
    }
}
