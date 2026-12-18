package io.github.muntashirakon.adb;

import org.bouncycastle.tls.Certificate;
import org.bouncycastle.tls.SignatureAndHashAlgorithm;
import org.bouncycastle.tls.TlsCredentialedSigner;
import org.bouncycastle.tls.crypto.TlsStreamSigner;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.Signature;

// Delegate the TLS CertificateVerify operation to Android Keystore. Never export the RSA private key.
final class DeviceSigner implements TlsCredentialedSigner {
    private final PrivateKey key;
    private final Certificate chain;
    DeviceSigner(PrivateKey key, Certificate chain) {
        this.key = key;
        this.chain = chain;
    }
    public Certificate getCertificate() { return chain; }
    public SignatureAndHashAlgorithm getSignatureAndHashAlgorithm() {
        return SignatureAndHashAlgorithm.rsa_pss_rsae_sha256;
    }
    public byte[] generateRawSignature(byte[] hash) throws IOException {
        throw new IOException("Solo TLS 1.3");
    }
    public TlsStreamSigner getStreamSigner() {
        return new TlsStreamSigner() {
            private final ByteArrayOutputStream data = new ByteArrayOutputStream();
            public OutputStream getOutputStream() { return data; }
            public byte[] getSignature() throws IOException {
                try {
                    Signature signature = Signature.getInstance("SHA256withRSA/PSS");
                    signature.initSign(key);
                    signature.update(data.toByteArray());
                    return signature.sign();
                } catch (GeneralSecurityException error) { throw new IOException(error); }
            }
        };
    }
}
