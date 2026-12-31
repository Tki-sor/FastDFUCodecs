package local.rules;

import java.lang.reflect.Field;
import java.util.*;

public final class CheckRuleTree {
    private static final class Other extends TreeMap<Integer,Object> {
        @Override public int size(){throw new AssertionError("custom map consulted");}
        @Override public Set<Map.Entry<Integer,Object>> entrySet(){throw new AssertionError("custom entries consulted");}
    }
    private static Field get(Object o,String name) throws Exception {
        var f=o.getClass().getDeclaredField(name);
        if(!f.trySetAccessible())throw new AssertionError("module closed");
        return f;
    }
    private static void fail(Object map,String reason) {
        Object r=RuleTree.scan(map);
        if(!reason.equals(r))throw new AssertionError("Expected "+reason+" got "+r);
    }
    private static TreeMap<Integer,Object> three(){
        var t=new TreeMap<Integer,Object>();
        for(int i:new int[]{2,1,3})t.put(i,new Object());
        return t;
    }
    public static void main(String[] args)throws Exception{
        if(args.length==1&&args[0].equals("closed")){
            fail(three(),"unavailable");
            System.out.println("tree_closed=ok");return;
        }
        int count=0;
        var rng=new Random(71981L);
        for(int n:new int[]{0,1,2,3,4,5,9,12,32,33,67,101,256,1024,2048,4096}){
            var ids=new ArrayList<Integer>();
            for(int i=0;i<n;i++)ids.add(i);
            for(int j=0;j<4;j++){
                Collections.shuffle(ids,rng);
                var t=new TreeMap<Integer,Object>();
                for(Integer k:ids)t.put(k,new Object());
                int stamp=get(t,"modCount").getInt(t);
                Object x=RuleTree.scan(t);
                if(!(x instanceof Object[] a) || a.length!=2*n)throw new AssertionError("valid tree "+n);
                int k=0;
                for(var entry:t.entrySet()){
                    if(a[k++]!=entry.getKey()||a[k++]!=entry.getValue())throw new AssertionError("entry order");
                }
                if(get(t,"modCount").getInt(t)!=stamp)throw new AssertionError("modified");
                count++;
            }
        }
        fail(null,"map_type");
        fail(new Other(),"map_type");
        var t=three();
        Field size=get(t,"size"),root=get(t,"root");
        Object node=root.get(t);
        Field color=get(node,"color"),parent=get(node,"parent"),left=get(node,"left");
        Object child=left.get(node);
        size.setInt(t,Integer.MAX_VALUE);fail(t,"size_limit");
        size.setInt(t,0);fail(t,"root_size");
        size.setInt(t,4);fail(t,"missing_nodes");
        size.setInt(t,3);
        color.setBoolean(node,false);fail(t,"red_root");
        color.setBoolean(node,true);
        color.setBoolean(child,true);fail(t,"black_height");
        color.setBoolean(child,false);
        parent.set(child,null);fail(t,"wrong_parent");
        parent.set(child,node);
        left.set(node,node);fail(t,"cycle_or_alias");
        left.set(node,child);
        get(child,"value").set(child,null);fail(t,"null_entry");
        System.out.println("tree_valid="+count+" tree_rejected=10 order=identity bounded=ok");
    }
}
