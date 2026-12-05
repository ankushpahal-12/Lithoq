# Spring Boot Full-Chain SSL/TLS Setup Guide for Lithoq

## The Android Issue: "Trust anchor for certification path not found"
Android devices do **not** dynamically fetch missing intermediate CA certificates over the network (unlike desktop web browsers). 
If your Spring Boot backend only serves its domain leaf certificate (`cert.pem`), Android will reject the handshake and throw:
`javax.net.ssl.SSLHandshakeException: Trust anchor for certification path not found`.

---

## 1. How to Build the Full Chain PKCS12 Keystore

If you obtain certificates from Let's Encrypt (Certbot), Sectigo, DigiCert, or your private internal PKI:

### Step A: Combine certificates in exact order (Leaf -> Intermediate -> Root)
```bash
cat domain_cert.pem intermediate_ca.pem root_ca.pem > fullchain.pem
```

### Step B: Export full chain and private key into PKCS12 (.p12)
```bash
openssl pkcs12 -export \
    -in fullchain.pem \
    -inkey domain_private_key.pem \
    -out keystore.p12 \
    -name lithoq \
    -CAfile root_ca.pem \
    -caname root
```
*(Choose a strong password for `keystore.p12`)*

---

## 2. Spring Boot `application.yml` Configuration

Place `keystore.p12` inside `src/main/resources/` (or specify an absolute path on your server):

```yaml
server:
  port: 8443
  ssl:
    enabled: true
    key-store: classpath:keystore.p12
    key-store-password: ${SSL_KEYSTORE_PASSWORD:YourStrongPasswordHere}
    key-store-type: PKCS12
    key-alias: lithoq
    protocol: TLS
    enabled-protocols: TLSv1.3,TLSv1.2
    ciphers:
      - TLS_AES_256_GCM_SHA384
      - TLS_CHACHA20_POLY1305_SHA256
      - TLS_AES_128_GCM_SHA256
      - TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384
      - TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384
```

---

## 3. How to Verify That Spring Boot is Sending the Complete Chain

Run this OpenSSL command against your running Spring Boot server:

```bash
openssl s_client -connect localhost:8443 -showcerts
```

### Expected Output:
Under `Certificate chain`, there must be **at least 2 certificates**:
```text
Certificate chain
 0 s:CN = api.lithoq.org
   i:CN = Lithoq Intermediate CA
 -----BEGIN CERTIFICATE-----
 ... (Leaf Certificate) ...
 -----END CERTIFICATE-----
 1 s:CN = Lithoq Intermediate CA
   i:CN = Lithoq Root CA
 -----BEGIN CERTIFICATE-----
 ... (Intermediate Certificate) ...
 -----END CERTIFICATE-----
```

If you see both `0` (leaf) and `1` (intermediate), Android will connect smoothly with zero SSL handshake errors!
