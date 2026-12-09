package com.autopack.service;

/** Test access to the package-private KSO-1 signer. */
public final class WpsSignature {
    private WpsSignature() {}
    public static String sign(String secret,String method,String uri,String contentType,String date,byte[] body){return WpsDriveClient.kso1(secret,method,uri,contentType,date,body);}
}
