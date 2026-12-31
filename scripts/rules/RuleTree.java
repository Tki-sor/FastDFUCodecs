package local.rules;

import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.TreeMap;

/**
 * Private diagnostic. Never call TreeMap iterators, get, size, comparison,
 * rule factories, key methods or user-defined equals/hashCode on a possibly damaged map.
 * Return the existing key/value references in in-order position, or a short failure code.
 */
public final class RuleTree {
    private static final int LIMIT=4096;
    private static final class Shape {
        private final Field root,size,modCount,left,right,parent,key,value,color;
        Shape() throws ReflectiveOperationException {
            var map=TreeMap.class;
            root=field(map,"root");
            size=field(map,"size");
            modCount=field(map,"modCount");
            Class<?> entry=root.getType();
            left=field(entry,"left");
            right=field(entry,"right");
            parent=field(entry,"parent");
            key=field(entry,"key");
            value=field(entry,"value");
            color=field(entry,"color");
        }
        private Field field(Class<?> c,String name) throws ReflectiveOperationException {
            Field f=c.getDeclaredField(name);
            if(!f.trySetAccessible())throw new IllegalAccessException();
            return f;
        }
    }
    private record Frame(Object node,Object up,int blacks,boolean upRed,boolean emit){}
    private RuleTree() {}

    /** The map must be a normal JDK TreeMap. No synchronization and no writes to the owner. */
    public static Object scan(Object map) {
        if(map==null||map.getClass()!=TreeMap.class)return "map_type";
        try {
            Shape shape=new Shape();
            int stamp=shape.modCount.getInt(map), n=shape.size.getInt(map);
            if(n<0 || n>LIMIT)return "size_limit";
            Object top=shape.root.get(map);
            if((n==0)!=(top==null))return "root_size";
            if(top!=null&&!shape.color.getBoolean(top))return "red_root";
            var seen=new IdentityHashMap<Object,Boolean>(n);
            var stack=new ArrayDeque<Frame>();
            stack.push(new Frame(top,null,0,false,false));
            Object[] result=new Object[2*n];
            int height=-1,j=0,visits=0;
            while(!stack.isEmpty()){
                if(++visits>3*n+1)return "visit_limit";
                Frame f=stack.pop();
                Object node=f.node;
                if(node==null){
                    if(height<0)height=f.blacks;
                    if(height!=f.blacks)return "black_height";
                    continue;
                }
                if(f.emit){
                    if(j>=result.length)return "count_overflow";
                    Object k=shape.key.get(node),v=shape.value.get(node);
                    if(k==null||v==null)return "null_entry";
                    result[j++]=k;
                    result[j++]=v;
                    continue;
                }
                if(seen.put(node,Boolean.TRUE)!=null)return "cycle_or_alias";
                if(seen.size()>n)return "excess_nodes";
                if(shape.parent.get(node)!=f.up)return "wrong_parent";
                boolean black=shape.color.getBoolean(node);
                if(!black&&f.upRed)return "double_red";
                int next=f.blacks+(black?1:0);
                stack.push(new Frame(shape.right.get(node),node,next,!black,false));
                stack.push(new Frame(node,null,0,false,true));
                stack.push(new Frame(shape.left.get(node),node,next,!black,false));
            }
            if(j!=2*n||seen.size()!=n)return "missing_nodes";
            if(shape.root.get(map)!=top||shape.size.getInt(map)!=n||shape.modCount.getInt(map)!=stamp)
                return "changed";
            return result;
        } catch(ReflectiveOperationException|RuntimeException|LinkageError unsupported) {
            return "unavailable";
        }
    }
}
