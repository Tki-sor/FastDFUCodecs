import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.GZIPInputStream;

/** Compare live overrides captured after each menu measurement. Summarize by ID and class, not file path. */
class CompareAtmModels {
    record Key(String name,String variant) {}
    record Run(int pair, int build,int round,Path folder) {
        String tag(){return pair+"-"+build+"-"+round;}
    }
    static final class Types {
        final Map<String,Integer> a=new TreeMap<>(), b=new TreeMap<>();
        void put(int build,String value) {(build==5?a:b).merge(value,1,Integer::sum);}
        boolean fixedDifference(){return a.size()==1 && b.size()==1 && !a.keySet().equals(b.keySet());}
    }
    static String safe(String s){return s.replace(',','_').replace('\n',' ').replace('\r',' ');}
    public static void main(String[] args)throws Exception {
        var root=Path.of(args[0]);
        int pairs=Integer.parseInt(args[1]);
        var runs=new ArrayList<Run>();
        for(int i=1;i<=pairs;i++)for(int r=1;r<=2;r++)for(int v=5;v<=6;v++)
            runs.add(new Run(i,v,r,root.resolve(i+"-0.1."+v).resolve("trials/"+r)));
        var first=new LinkedHashMap<Key,String>();
        var changed=new LinkedHashMap<Key,Types>();
        var strings=new HashMap<String,String>();
        int[] seen=new int[2];
        for(var run:runs){
            var path=run.folder.resolve("model-types.gz");
            try(var in=new DataInputStream(new BufferedInputStream(new GZIPInputStream(Files.newInputStream(path))))){
                int size=in.readInt();
                var ids=new HashSet<Key>(size);
                if(!first.isEmpty() && size!=first.size())throw new IOException("Key count changed: "+run.tag());
                for(int i=0;i<size;i++){
                    var id=new Key(in.readUTF(),in.readUTF());
                    String raw=in.readUTF();
                    String type=strings.computeIfAbsent(raw,x->x);
                    if(!ids.add(id))throw new IOException("Duplicate key");
                    if(seen[0]+seen[1]==0){first.put(id,type);continue;}
                    String old=first.get(id);
                    if(old==null)throw new IOException("New key in "+run.tag());
                    if(!type.equals(old)||changed.containsKey(id)){
                        var t=changed.computeIfAbsent(id,ignored->{
                            var value=new Types();
                            if(seen[0]>0)value.a.put(old,seen[0]);
                            if(seen[1]>0)value.b.put(old,seen[1]);
                            return value;
                        });
                        t.put(run.build,type);
                    }
                }
                if(in.read()!=-1)throw new IOException("Trailing inventory bytes");
                seen[run.build-5]++;
            }
        }
        var categories=new TreeMap<String,Integer>();
        int oldVar=0,newVar=0,fixed=0,unique=0;
        for(var item:changed.entrySet()){
            var t=item.getValue();
            if(t.a.size()>1)oldVar++;
            if(t.b.size()>1)newVar++;
            if(t.fixedDifference())fixed++;
            if(!t.a.keySet().containsAll(t.b.keySet()))unique++;
            String cause=safe(item.getKey().name)+","+safe(String.join(" / ",t.a.keySet()))+","+safe(String.join(" / ",t.b.keySet()));
            categories.merge(cause,1,Integer::sum);
        }
        try(var out=new PrintWriter(Files.newBufferedWriter(Path.of(args[2])))){
            out.println("model_id,types_015,types_016,keys");
            for(var row:categories.entrySet())out.println(row.getKey()+","+row.getValue());
            if(out.checkError())throw new IOException("Writing model categories");
        }
        System.out.println("runs="+runs.size()+" keys_each="+first.size()+" key_set_mismatches=0 variable_types="+changed.size()
                +" variable_within_015="+oldVar+" variable_within_016="+newVar+" fixed_version_difference="+fixed
                +" observed_only_in_016_for_key="+unique);
    }
}
