package dev.fastdfu;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.IdentityHashMap;

/** One call per verified class initializer. No optional classes in descriptors or class literals. */
public final class ResourcefulGuard {
    private static final String BASE="com.teamresourceful.resourcefullib.common.registry.";
    private static final String ROOT=BASE+"neoforge.NeoForgeResourcefulRegistry";
    private static final String CHILD=BASE+"ResourcefulRegistryChild";
    private static final String DEFERRED="net.neoforged.neoforge.registries.DeferredRegister";
    private ResourcefulGuard() {}

    public static boolean matches(Class<?> caller,Class<?> api,Class<?> facade,Object[] values,int[] parents){
        boolean fast;
        try{
            fast=Options.RESOURCEFUL_FACTORIES && check(caller,api,facade,values,parents);
        }catch(ReflectiveOperationException | RuntimeException | LinkageError unavailable){
            fast=false;
        }
        if(Options.DIAGNOSTICS)
            System.err.println("[fastdfucodecs] resourceful fast="+fast+" "+caller.getName());
        return fast;
    }

    private static boolean check(Class<?> caller,Class<?> api,Class<?> facade,Object[] values,int[] parents)
            throws ReflectiveOperationException {
        String mod=switch(caller.getName()){
            case "earth.terrarium.adastra.common.registry.ModItems",
                 "earth.terrarium.adastra.common.registry.ModBlocks" -> "ad_astra";
            case "earth.terrarium.handcrafted.common.registry.ModItems",
                 "earth.terrarium.handcrafted.common.registry.ModBlocks" -> "handcrafted";
            default -> null;
        };
        ClassLoader loader=ResourcefulGuard.class.getClassLoader();
        ModuleLayer layer=ResourcefulGuard.class.getModule().getLayer();
        Module lib=api.getModule();
        if(mod==null || loader==null || layer==null || caller.getClassLoader()!=loader
                || caller.getModule().getLayer()!=layer || !mod.equals(caller.getModule().getName())
                || !api.isInterface() || !(BASE+"ResourcefulRegistry").equals(api.getName())
                || !(BASE+"ResourcefulRegistries").equals(facade.getName())
                || api.getClassLoader()!=loader || lib.getLayer()!=layer || !"resourcefullib".equals(lib.getName())
                || facade.getModule()!=lib || values.length==0 || parents.length!=values.length)return false;

        // Only read fields of the already-created, exact implementation classes. A closed package,
        // unexpected field, alias, null or delegated receiver selects the untouched indy sequence.
        Field parent=null,register=null;
        var seen=new IdentityHashMap<Object,Boolean>(values.length+2);
        for(int i=0;i<values.length;i++){
            Object value=values[i];
            if(!api.isInstance(value) || seen.put(value,Boolean.TRUE)!=null)return false;
            Class<?> type=value.getClass();
            if(type.getModule()!=lib)return false;
            int from=parents[i];
            if(from==-1){
                if(!ROOT.equals(type.getName()))return false;
                if(register==null){
                    register=type.getDeclaredField("register");
                    Class<?> def=register.getType();
                    if(!DEFERRED.equals(def.getName()) || def.getClassLoader()!=loader
                            || def.getModule().getLayer()!=layer || !"neoforge".equals(def.getModule().getName())
                            || !readable(register))return false;
                }
                Object delegate=register.get(value);
                if(delegate==null || delegate.getClass()!=register.getType() || seen.put(delegate,Boolean.TRUE)!=null)
                    return false;
            }else{
                if(from<0 || from>=i || !CHILD.equals(type.getName()))return false;
                if(parent==null){
                    parent=type.getDeclaredField("parent");
                    if(parent.getType()!=api || !readable(parent))return false;
                }
                if(parent.get(value)!=values[from])return false;
            }
        }
        return register!=null && parent!=null;
    }

    private static boolean readable(Field f){
        return f.getModifiers()==(Modifier.PRIVATE|Modifier.FINAL) && f.trySetAccessible();
    }
}
