package com.cma.nodegateway.infra.grpc;

import io.grpc.Context;
import io.grpc.Contexts;
import io.grpc.Grpc;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import net.devh.boot.grpc.server.interceptor.GrpcGlobalServerInterceptor;
import org.springframework.stereotype.Component;

import javax.naming.InvalidNameException;
import javax.naming.ldap.LdapName;
import javax.naming.ldap.Rdn;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;

/**
 * 节点长连接的 mTLS 校验（架构 3.3、8）：传输层已要求客户端证书（ClientAuth.REQUIRE），
 * 此拦截器再做一次兜底检查：无客户端证书的连接一律以 UNAUTHENTICATED 拒绝。
 */
@Component
@GrpcGlobalServerInterceptor
public class ClientCertificateInterceptor implements ServerInterceptor {

    /** 当前 gRPC 调用中客户端证书的 CN（节点身份）。 */
    public static final Context.Key<String> CLIENT_COMMON_NAME = Context.key("cma.client.commonName");

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers,
            ServerCallHandler<ReqT, RespT> next) {
        SSLSession sslSession = call.getAttributes().get(Grpc.TRANSPORT_ATTR_SSL_SESSION);
        if (sslSession == null) {
            call.close(Status.UNAUTHENTICATED.withDescription("mTLS required"), new Metadata());
            return new ServerCall.Listener<>() {
            };
        }
        String commonName;
        try {
            Certificate[] certificates = sslSession.getPeerCertificates();
            if (certificates.length == 0 || !(certificates[0] instanceof X509Certificate x509)) {
                call.close(Status.UNAUTHENTICATED.withDescription("client certificate required"), new Metadata());
                return new ServerCall.Listener<>() {
                };
            }
            commonName = commonName(x509);
        } catch (SSLPeerUnverifiedException expected) {
            call.close(Status.UNAUTHENTICATED.withDescription("client certificate required"), new Metadata());
            return new ServerCall.Listener<>() {
            };
        }
        Context context = Context.current().withValue(CLIENT_COMMON_NAME, commonName);
        return Contexts.interceptCall(context, call, headers, next);
    }

    private static String commonName(X509Certificate certificate) {
        String dn = certificate.getSubjectX500Principal().getName();
        try {
            LdapName name = new LdapName(dn);
            for (Rdn rdn : name.getRdns()) {
                if ("CN".equalsIgnoreCase(rdn.getType())) {
                    return String.valueOf(rdn.getValue());
                }
            }
        } catch (InvalidNameException ignored) {
            // 无法解析时退化为完整主体名
        }
        return dn;
    }
}
