package com.cma.nodegateway.infra.grpc;

import io.grpc.Attributes;
import io.grpc.Grpc;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.Status;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;
import javax.security.auth.x500.X500Principal;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ClientCertificateInterceptorTest {

    private final ClientCertificateInterceptor interceptor = new ClientCertificateInterceptor();

    @SuppressWarnings("unchecked")
    private ServerCall<String, String> call(Attributes attributes) {
        ServerCall<String, String> call = mock(ServerCall.class);
        when(call.getAttributes()).thenReturn(attributes);
        return call;
    }

    @Test
    @SuppressWarnings("unchecked")
    void rejectsPlaintextCallWithoutSslSession() {
        ServerCall<String, String> call = call(Attributes.EMPTY);
        ServerCallHandler<String, String> next = mock(ServerCallHandler.class);
        interceptor.interceptCall(call, new Metadata(), next);
        verify(call).close(any(Status.class), any(Metadata.class));
        verify(next, never()).startCall(any(), any());
        Status status = captureClosedStatus(call);
        assertEquals(Status.Code.UNAUTHENTICATED, status.getCode());
    }

    @Test
    @SuppressWarnings("unchecked")
    void rejectsSessionWithoutPeerCertificate() throws Exception {
        SSLSession ssl = mock(SSLSession.class);
        when(ssl.getPeerCertificates()).thenThrow(new SSLPeerUnverifiedException("none"));
        ServerCall<String, String> call = call(Attributes.newBuilder()
                .set(Grpc.TRANSPORT_ATTR_SSL_SESSION, ssl).build());
        ServerCallHandler<String, String> next = mock(ServerCallHandler.class);
        interceptor.interceptCall(call, new Metadata(), next);
        verify(call).close(any(Status.class), any(Metadata.class));
        verify(next, never()).startCall(any(), any());
        assertEquals(Status.Code.UNAUTHENTICATED, captureClosedStatus(call).getCode());
    }

    @Test
    @SuppressWarnings("unchecked")
    void rejectsNonX509Certificate() throws Exception {
        SSLSession ssl = mock(SSLSession.class);
        when(ssl.getPeerCertificates()).thenReturn(new Certificate[] {mock(Certificate.class)});
        ServerCall<String, String> call = call(Attributes.newBuilder()
                .set(Grpc.TRANSPORT_ATTR_SSL_SESSION, ssl).build());
        ServerCallHandler<String, String> next = mock(ServerCallHandler.class);
        interceptor.interceptCall(call, new Metadata(), next);
        verify(next, never()).startCall(any(), any());
        assertEquals(Status.Code.UNAUTHENTICATED, captureClosedStatus(call).getCode());
    }

    @Test
    @SuppressWarnings("unchecked")
    void acceptsX509ClientCertificateAndPropagatesCommonName() throws Exception {
        SSLSession ssl = mock(SSLSession.class);
        X509Certificate cert = mock(X509Certificate.class);
        when(cert.getSubjectX500Principal()).thenReturn(new X500Principal("CN=node-cert,O=cma"));
        when(ssl.getPeerCertificates()).thenReturn(new Certificate[] {cert});
        Attributes attributes = Attributes.newBuilder()
                .set(Grpc.TRANSPORT_ATTR_SSL_SESSION, ssl).build();
        ServerCall<String, String> call = call(attributes);
        AtomicReference<String> seenCommonName = new AtomicReference<>();
        ServerCallHandler<String, String> next = (c, headers) -> {
            seenCommonName.set(ClientCertificateInterceptor.CLIENT_COMMON_NAME.get());
            return new ServerCall.Listener<>() {
            };
        };
        interceptor.interceptCall(call, new Metadata(), next);
        assertEquals("node-cert", seenCommonName.get());
        verify(call, never()).close(any(Status.class), any(Metadata.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void fallsBackToSubjectNameWhenCertificateSubjectNotLdap() throws Exception {
        SSLSession ssl = mock(SSLSession.class);
        X509Certificate cert = mock(X509Certificate.class);
        when(cert.getSubjectX500Principal()).thenReturn(new X500Principal("CN=fallback"));
        when(ssl.getPeerCertificates()).thenReturn(new Certificate[] {cert});
        ServerCall<String, String> call = call(Attributes.newBuilder()
                .set(Grpc.TRANSPORT_ATTR_SSL_SESSION, ssl).build());
        AtomicReference<String> seen = new AtomicReference<>();
        ServerCallHandler<String, String> next = (c, headers) -> {
            seen.set(ClientCertificateInterceptor.CLIENT_COMMON_NAME.get());
            return new ServerCall.Listener<>() {
            };
        };
        interceptor.interceptCall(call, new Metadata(), next);
        assertEquals("fallback", seen.get());
    }

    @Test
    void contextKeyAbsentOutsideCall() {
        assertNull(ClientCertificateInterceptor.CLIENT_COMMON_NAME.get());
    }

    @SuppressWarnings("unchecked")
    private static Status captureClosedStatus(ServerCall<String, String> call) {
        org.mockito.ArgumentCaptor<Status> captor = org.mockito.ArgumentCaptor.forClass(Status.class);
        verify(call).close(captor.capture(), any(Metadata.class));
        return captor.getValue();
    }
}
