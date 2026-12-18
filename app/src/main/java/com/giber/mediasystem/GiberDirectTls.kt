package com.giber.mediasystem

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.ByteArrayInputStream
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.*
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils
import org.bouncycastle.operator.ContentSigner
import org.bouncycastle.operator.DefaultSignatureAlgorithmIdentifierFinder
import java.io.OutputStream

/** Independent CA: private signing key stays in AndroidKeyStore. Only the public CA is exported. */
internal object GiberDirectTls {
    private const val alias = "giber_direct_ca_v1"
    private const val day = 86400000L
    private val random = SecureRandom()
    private val name = X500Name("CN=Giber Direct Access CA")
    private fun serial() = BigInteger(159, random).setBit(158)
    private fun ecPair(): KeyPair = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()
    // Use platform JCA for signing, including non-exportable AndroidKeyStore keys.
    private fun signer(key: PrivateKey): ContentSigner {
        val signature = Signature.getInstance("SHA256withECDSA").apply { initSign(key) }
        return object : ContentSigner {
            override fun getAlgorithmIdentifier() = DefaultSignatureAlgorithmIdentifierFinder().find("SHA256withECDSA")
            override fun getOutputStream(): OutputStream = object : OutputStream() {
                override fun write(b: Int) { signature.update(b.toByte()) }
                override fun write(b: ByteArray, off: Int, len: Int) { signature.update(b, off, len) }
            }
            override fun getSignature(): ByteArray = signature.sign()
        }
    }
    private fun parse(bytes: ByteArray): X509Certificate = CertificateFactory.getInstance("X.509")
        .generateCertificate(ByteArrayInputStream(bytes)) as X509Certificate
    internal fun root(pair: KeyPair): X509Certificate {
        val now = System.currentTimeMillis()
        val ext = JcaX509ExtensionUtils()
        val b = JcaX509v3CertificateBuilder(name, serial(), Date(now - day), Date(now + 3650L * day), name, pair.public)
        b.addExtension(Extension.basicConstraints, true, BasicConstraints(0))
        b.addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.keyCertSign or KeyUsage.cRLSign))
        b.addExtension(Extension.subjectKeyIdentifier, false, ext.createSubjectKeyIdentifier(pair.public))
        b.addExtension(Extension.authorityKeyIdentifier, false, ext.createAuthorityKeyIdentifier(pair.public))
        return parse(b.build(signer(pair.private)).encoded).also { it.verify(pair.public); it.checkValidity() }
    }
    internal fun leaf(ip: String, ca: X509Certificate, caKey: PrivateKey, pair: KeyPair): X509Certificate {
        val address = InetAddress.getByName(ip)
        require(address is java.net.Inet4Address && address.hostAddress == ip && address.isSiteLocalAddress && !address.isLoopbackAddress)
        val now = System.currentTimeMillis()
        val ext = JcaX509ExtensionUtils()
        val b = JcaX509v3CertificateBuilder(X500Name.getInstance(ca.subjectX500Principal.encoded), serial(),
            Date(now - day), Date(minOf(now + 90L * day, ca.notAfter.time)), X500Name("CN=giber.local"), pair.public)
        b.addExtension(Extension.basicConstraints, true, BasicConstraints(false))
        b.addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.digitalSignature))
        b.addExtension(Extension.extendedKeyUsage, false, ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth))
        b.addExtension(Extension.subjectAlternativeName, false, GeneralNames(arrayOf(
            GeneralName(GeneralName.dNSName, "giber.local"), GeneralName(GeneralName.iPAddress, ip))))
        b.addExtension(Extension.subjectKeyIdentifier, false, ext.createSubjectKeyIdentifier(pair.public))
        b.addExtension(Extension.authorityKeyIdentifier, false, ext.createAuthorityKeyIdentifier(ca))
        return parse(b.build(signer(caKey)).encoded).also { it.verify(ca.publicKey); it.checkValidity() }
    }
    @Synchronized fun context(context: Context, ip: String): SSLContext {
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val caFile = AtomicFile(java.io.File(context.noBackupFilesDir, "giber_direct_root.cer"))
        if (!keys.containsAlias(alias)) {
            check(!caFile.baseFile.exists()) { "Direct CA key missing; reset required" }
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
                initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .setUserAuthenticationRequired(false).build())
            }.generateKeyPair()
        }
        val privateKey = keys.getKey(alias, null) as PrivateKey
        val publicKey = keys.getCertificate(alias).publicKey
        val ca = if (caFile.baseFile.exists()) parse(caFile.readFully()) else {
            val cert = root(KeyPair(publicKey, privateKey))
            val out = caFile.startWrite()
            try { out.write(cert.encoded); caFile.finishWrite(out) }
            catch (e: Exception) { caFile.failWrite(out); throw e }
            cert
        }
        ca.checkValidity(); ca.verify(publicKey)
        check(ca.publicKey.encoded.contentEquals(publicKey.encoded) && ca.basicConstraints == 0)
        val pair = ecPair()
        val cert = leaf(ip, ca, privateKey, pair)
        return ssl(pair, cert, ca)
    }
    @Synchronized fun publicCertificate(context: Context): ByteArray {
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val publicKey = keys.getCertificate(alias)?.publicKey ?: error("CA not initialized")
        val cert = parse(AtomicFile(java.io.File(context.noBackupFilesDir, "giber_direct_root.cer")).readFully())
        cert.checkValidity(); cert.verify(publicKey)
        check(cert.publicKey.encoded.contentEquals(publicKey.encoded) && cert.basicConstraints == 0)
        return cert.encoded
    }
    internal fun ssl(pair: KeyPair, cert: X509Certificate, ca: X509Certificate): SSLContext {
        val password = BigInteger(128, random).toString(16).toCharArray()
        try {
            val store = KeyStore.getInstance("PKCS12").apply { load(null, null) }
            store.setKeyEntry("direct", pair.private, password, arrayOf(cert, ca))
            val km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            km.init(store, password)
            return SSLContext.getInstance("TLS").apply { init(km.keyManagers, null, null) }
        } finally { password.fill('\u0000') }
    }
}
