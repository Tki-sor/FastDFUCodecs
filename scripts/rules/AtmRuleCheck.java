package fastdfuprobe.atm;

import java.lang.reflect.*;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Temporary probe. Read once on the title screen before opening the save. */
final class AtmRuleCheck {
    private static final String RULES="net.minecraft.world.level.GameRules";
    private static final String HELPER="local.rules.RuleTree";
    private static Field field(Class<?> cls,String name) throws ReflectiveOperationException {
        Field f=cls.getDeclaredField(name);
        if(!f.trySetAccessible())throw new IllegalAccessException();
        return f;
    }
    private static String no(String code){return "status=reject reason="+code;}
    static String verify(){
        String stage="observer";
        try {
            Module module=ModuleLayer.boot().findModule("fastdfu.rulescan").orElseThrow();
            Class<?> inspector=Class.forName(module,HELPER);
            if(inspector==null||inspector.getModule()!=module)return no(stage);
            Method scan=inspector.getMethod("scan",Object.class);
            stage="game_class";
            ClassLoader l=AtmRuleCheck.class.getClassLoader();
            Class<?> game=Class.forName(RULES,false,l);
            Class<?> key=Class.forName(RULES+"$Key",false,l);
            Class<?> type=Class.forName(RULES+"$Type",false,l);
            if(game.getModule()!=key.getModule()||game.getModule()!=type.getModule())return no(stage);
            stage="game_fields";
            Field rules=field(game,"GAME_RULE_TYPES"),id=field(key,"id");
            if(!Modifier.isStatic(rules.getModifiers())||rules.getType()!=Map.class
                    ||Modifier.isStatic(id.getModifiers())||id.getType()!=String.class)return no(stage);
            Object map=rules.get(null);
            stage="tree";
            Object x=scan.invoke(null,map);
            if(x instanceof String why)return no(why);
            Object[] nodes=(Object[])x;
            if(nodes.length<6||nodes.length>8192||(nodes.length&1)!=0)return no("entries");
            stage="ids";
            MessageDigest md=MessageDigest.getInstance("SHA-256");
            String previous=null;
            int tf=0;
            for(int i=0;i<nodes.length;i+=2){
                if(nodes[i].getClass()!=key||nodes[i+1].getClass()!=type)return no("entry_type");
                String now=(String)id.get(nodes[i]);
                if(now==null||now.isEmpty()||now.length()>2048)return no("id");
                if(previous!=null&&previous.compareTo(now)>=0)return no("order");
                previous=now;
                byte[] bytes=now.getBytes(StandardCharsets.UTF_8);
                md.update((byte)(bytes.length>>>8));md.update((byte)bytes.length);md.update(bytes);
                tf|=switch(now){
                    case "tfEnforcedProgression" -> 1;
                    case "playersTfPortalDefaultDelay" -> 2;
                    case "playersTfPortalCreativeDelay" -> 4;
                    default -> 0;
                };
            }
            stage="recheck";
            Object again=scan.invoke(null,map);
            if(rules.get(null)!=map||!(again instanceof Object[] second)||second.length!=nodes.length)
                return no("unstable");
            for(int i=0;i<nodes.length;i++)if(second[i]!=nodes[i])return no("unstable");
            String detail=" entries="+nodes.length/2+" tf_mask="+tf+" ids_sha256="+HexFormat.of().formatHex(md.digest());
            if(tf!=7)return no("tf_incomplete")+detail;
            return "status=ok"+detail;
        } catch(Exception|LinkageError failure){return no(stage);}
    }
}
