package com.ksm.central.v2.core;

/** Turns a secret into text that is safe to keep on disk, and back. Android uses the Keystore. */
public interface SecretCodec {
    String encrypt(String plain) throws Exception;

    String decrypt(String stored) throws Exception;
}
