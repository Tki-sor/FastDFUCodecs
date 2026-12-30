package dev.fastdfu;

import java.security.MessageDigest;
import java.util.HexFormat;

/**
 * Only the exact verified Guava array implementation can substitute indexed
 * access for iterator callbacks. Never remember a player's inventory or lists.
 */
public final class InventoryParts {
    private InventoryParts() {}
    private static final Class<?> REGULAR=regularType();

    private static boolean exact(Class<?> type,String hex) throws Exception {
        try(var in=type.getResourceAsStream("/"+type.getName().replace('.','/')+".class")){
            return in!=null && MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(in.readNBytes(65536)),
                    HexFormat.of().parseHex(hex));
        }
    }
    private static Class<?> regularType(){
        try{
            Class<?> type=Class.forName("com.google.common.collect.RegularImmutableList",false,
                    InventoryParts.class.getClassLoader());
            return exact(type,"E0438E881DA44062F9C26460EF3B776A80C0BDCCFC3E2C58102CD4E1A1DDE97A")
                    && exact(type.getSuperclass(),"6176C0C46446208DC316B725B6A831A9C5D35A96B913CA1EFE8F1DA068DD9A2D")
                    ? type : null;
        }catch(Exception | LinkageError unsupported){return null;}
    }
    public static boolean indexed(Object parts){
        boolean valid=parts!=null && parts.getClass()==REGULAR;
        if(Options.DIAGNOSTICS)(valid ? Stats.INVENTORY_INDEX : Stats.INVENTORY_FALLBACK).hit();
        return valid;
    }
}
