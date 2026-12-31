import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Compare sorted post-reload client recipe keys. Raw game identifiers stay in
 * the isolated game. Only counts, digests and namespace-level changes leave it.
 */
class AtmSurveyRecipes {
    static final List<String> VERSIONS=List.of("none","0.1.6","0.1.7","0.1.8");
    static final Pattern ID=Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    static void require(boolean value,String why){if(!value)throw new IllegalArgumentException(why);}
    static String ns(String id){return id.substring(0,id.indexOf(':'));}
    static void put(MessageDigest digest,String key){
        digest.update(key.getBytes(StandardCharsets.UTF_8));digest.update((byte)0);
    }
    static String digest(MessageDigest md){return HexFormat.of().formatHex(md.digest());}
    static Set<String> read(Path game,List<String> arms,int v,int width,int block,Map<String,int[]> counts,PrintWriter ids)throws Exception{
        String version=arms.get(v);
        Path trial=game.resolve(block+"-"+version).resolve("trials/2");
        require(Files.isRegularFile(trial.resolve("complete")),"Missing completed client");
        var events=Files.readAllLines(trial.resolve("probe.txt"));
        String timing=events.stream().filter(s->s.matches("\\d+ reload_client .*")).findFirst().orElseThrow();
        int expected=Integer.parseInt(timing.substring(timing.lastIndexOf("recipes=")+8));
        var lines=Files.readAllLines(trial.resolve("recipe-ids.txt"));
        var full=MessageDigest.getInstance("SHA-256");
        var others=MessageDigest.getInstance("SHA-256");
        var keys=HashSet.<String>newHashSet(lines.size());
        int sawmill=0;
        String prev="";
        for(String id:lines){
            require(ID.matcher(id).matches() && prev.compareTo(id)<0 && keys.add(id),"Invalid order or duplicate ID");
            prev=id;
            put(full,id);
            if(id.startsWith("sawmill:"))sawmill++;
            else put(others,id);
            counts.computeIfAbsent(id,x->new int[width])[v]++;
        }
        require(keys.size()==expected && !keys.isEmpty(),"Client count changed before inventory");
        ids.println(block+","+version+","+keys.size()+","+sawmill+","+(keys.size()-sawmill)+","+digest(full)+","+digest(others));
        return keys;
    }
    static void changes(List<String> arms,int block,int a,int b,List<Set<String>> groups,PrintWriter report){
        var delta=new TreeMap<String,int[]>();
        var x=groups.get(a);var y=groups.get(b);
        for(String id:x)if(!y.contains(id))delta.computeIfAbsent(ns(id),k->new int[2])[0]++;
        for(String id:y)if(!x.contains(id))delta.computeIfAbsent(ns(id),k->new int[2])[1]++;
        if(delta.isEmpty())delta.put("(identical)",new int[2]);
        for(var e:delta.entrySet()){
            int[] n=e.getValue();
            report.println(block+","+arms.get(a)+","+arms.get(b)+","+e.getKey()+","+n[0]+","+n[1]);
        }
    }
    public static void main(String[] args)throws Exception{
        Path game=Path.of(args[0]),out=Path.of(args[1]);
        int n=Integer.parseInt(args[2]);
        var arms=args.length==3?VERSIONS:List.of(args).subList(3,args.length);
        int width=arms.size();
        require(arms.equals(VERSIONS)||arms.equals(VERSIONS.subList(0,3))||arms.equals(List.of("0.1.8","0.1.9"))
                ||arms.equals(List.of("none","0.1.8","0.1.9"))||arms.equals(List.of("0.1.9","0.1.10"))
                ||arms.equals(List.of("none","0.1.9","0.1.10")),"Expected direct survey versions");
        var frequencies=new HashMap<String,int[]>();
        try(var ids=new PrintWriter(Files.newBufferedWriter(out.resolve("recipe-ids.csv")));
            var pairs=new PrintWriter(Files.newBufferedWriter(out.resolve("recipe-id-differences.csv")));
            var variants=new PrintWriter(Files.newBufferedWriter(out.resolve("recipe-id-frequencies.csv")))){
            ids.println("block,version,count,sawmill,other,all_sha256,other_sha256");
            pairs.println("block,reference,candidate,namespace,reference_only,candidate_only");
            variants.print("namespace");
            for(String version:arms)variants.print(",count_"+version.replace(".",""));
            variants.println(",distinct_ids");
            for(int k=1;k<=n;k++){
                var groups=new ArrayList<Set<String>>();
                for(int i=0;i<width;i++)groups.add(read(game,arms,i,width,k,frequencies,ids));
                for(int i=0;i<width;i++)for(int j=i+1;j<width;j++)changes(arms,k,i,j,groups,pairs);
            }
            int common=0,systematic=0;
            var byFrequency=new TreeMap<String,Integer>();
            for(var e:frequencies.entrySet()){
                var m=e.getValue();
                if(Arrays.stream(m).allMatch(x->x==n)){common++;continue;}
                int candidate=m[width-1];
                if((candidate==n || candidate==0) && Arrays.stream(m).anyMatch(x->x==n-candidate))systematic++;
                var key=new StringJoiner(",").add(ns(e.getKey()));
                for(int count:m)key.add(Integer.toString(count));
                byFrequency.merge(key.toString(),1,Integer::sum);
            }
            for(var e:byFrequency.entrySet())variants.println(e.getKey()+","+e.getValue());
            if(ids.checkError()||pairs.checkError()||variants.checkError())throw new IOException("Output failure");
            System.out.println("blocks="+n+" common="+common+" union="+frequencies.size()+" candidate_present_vs_absent="+systematic);
        }
    }
}
