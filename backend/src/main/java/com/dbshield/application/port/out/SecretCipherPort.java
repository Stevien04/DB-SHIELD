package com.dbshield.application.port.out;

/** Cifrado simétrico de secretos guardados en la base interna (tokens de terceros). */
public interface SecretCipherPort {
    String encrypt(String plain);
    String decrypt(String cipherText);
}
