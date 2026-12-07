package com.share.connect.security;

import android.content.Context;
import android.security.KeyPairGeneratorSpec;
import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.interfaces.ECPublicKey;
import java.util.Date;
import javax.security.auth.x500.X500Principal;

public final class E01AuthKeyCompat {
    public static ECPublicKey generate(Context context, String alias) throws GeneralSecurityException {
        // On API 22 the provider's RSA-named generator accepts EC through its legacy spec.
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA", "AndroidKeyStore");
        KeyPairGeneratorSpec spec = new KeyPairGeneratorSpec.Builder(context)
                .setAlias(alias)
                .setKeyType("EC")
                .setKeySize(256)
                .setSubject(new X500Principal("CN=MiAuto"))
                .setSerialNumber(BigInteger.ONE)
                .setStartDate(new Date(0))
                .setEndDate(new Date(2461449600000L))
                .build();
        generator.initialize(spec);
        PublicKey key = generator.generateKeyPair().getPublic();
        BigInteger p256Order = new BigInteger("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551", 16);
        if (!(key instanceof ECPublicKey) || !p256Order.equals(((ECPublicKey) key).getParams().getOrder())) {
            throw new GeneralSecurityException("AndroidKeyStore did not create a P-256 key");
        }
        return (ECPublicKey) key;
    }
}
