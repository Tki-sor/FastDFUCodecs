import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.*;

/** Offline summaries, no external dependencies. Differences are reference minus candidate. */
class AtmSurveyStats {
    static final long SEED=0xA710017L;

    record Key(int block,int round,String version){}
    record Comparison(String reference,String candidate){}
    record Bounds(double lo,double hi){}
    static void require(boolean condition,String error){
        if(!condition)throw new IllegalArgumentException(error);
    }
    static String[] fields(String row){
        // Read-AtmSurvey exports scalar-only CSV without commas or quotes inside values.
        String[] a=row.split(",",-1);
        for(int i=0;i<a.length;i++){
            String s=a[i];
            if(s.startsWith("\"") && s.endsWith("\"") && s.length()>=2)s=s.substring(1,s.length()-1);
            require(s.indexOf('"')<0,"Unexpected embedded CSV quotes");
            a[i]=s;
        }
        return a;
    }
    static double mean(double[] data){return Arrays.stream(data).average().orElseThrow();}
    static double median(double[] data){
        double[] x=data.clone();
        Arrays.sort(x);
        return (x[(x.length-1)/2]+x[x.length/2])/2;
    }
    static double quantile(double[] sorted,double p){
        double at=(sorted.length-1)*p;
        int i=(int)at;
        return sorted[i]+(at-i)*(sorted[Math.min(i+1,sorted.length-1)]-sorted[i]);
    }
    static int enumerate(double[] x,double[] all,int offset,int remaining,double total){
        if(remaining==0)all[offset++]=total/x.length;
        else for(double value:x)offset=enumerate(x,all,offset,remaining-1,total+value);
        return offset;
    }
    // Resample entire paired blocks, never individual JVMs or profiler samples.
    static Bounds bootstrap(double[] diff){
        int n=diff.length;
        if(n<3)return new Bounds(Double.NaN,Double.NaN);
        double[] samples;
        if(n<=6){
            samples=new double[(int)Math.pow(n,n)];
            require(enumerate(diff,samples,0,n,0.0)==samples.length,"Bootstrap size");
        }else{
            samples=new double[100_000];
            var rng=new SplittableRandom(SEED);
            for(int i=0;i<samples.length;i++){
                double sum=0;
                for(int j=0;j<n;j++)sum+=diff[rng.nextInt(n)];
                samples[i]=sum/n;
            }
        }
        Arrays.sort(samples);
        return new Bounds(quantile(samples,0.025),quantile(samples,0.975));
    }
    static String fmt(double v){
        if(!Double.isFinite(v))return "";
        return String.format(Locale.ROOT,"%.4f",v);
    }
    static void analyze(Path root) throws IOException {
        var input=Files.readAllLines(root.resolve("trials.csv"));
        String[] columns=fields(input.getFirst());
        List<String> names=List.of(columns);
        var data=new HashMap<Key,String[]>();
        var blocks=new TreeSet<Integer>();
        var versions=new TreeSet<String>();
        var digest=new HashMap<String,String>();
        for(String line:input.subList(1,input.size())){
            var row=fields(line);
            require(row.length==columns.length,"Row width");
            int block=Integer.parseInt(row[names.indexOf("block")]),round=Integer.parseInt(row[names.indexOf("round")]);
            String version=row[names.indexOf("version")],mod=row[names.indexOf("mod_sha256")];
            require((round==1||round==2) && block>0,"Bad block");
            require(digest.computeIfAbsent(version,k->mod).equals(mod),"Changed mod");
            require(data.put(new Key(block,round,version),row)==null,"Duplicate run");
            blocks.add(block);versions.add(version);
        }
        List<String> arms;
        if(versions.contains("opcodes")){
            String base=versions.contains("0.1.8")?"0.1.8":"0.1.7";
            arms=List.of(base,"opcodes");
            require(digest.get("opcodes").equals(digest.get(base)),"Companion mod changed");
        }else{
            arms=versions.contains("0.1.8")?List.of("none","0.1.6","0.1.7","0.1.8"):List.of("none","0.1.6","0.1.7");
            require("none".equals(digest.get("none")),"Missing baseline");
        }
        require(versions.equals(Set.copyOf(arms)),"Unexpected survey versions");
        require(data.size()==blocks.size()*versions.size()*2,"Incomplete blocks");
        var comparisons=new ArrayList<Comparison>();
        for(int i=0;i<arms.size();i++)for(int j=i+1;j<arms.size();j++)
            comparisons.add(new Comparison(arms.get(i),arms.get(j)));
        try(var stats=new PrintWriter(Files.newBufferedWriter(root.resolve("summary.csv")));
            var pairs=new PrintWriter(Files.newBufferedWriter(root.resolve("pairs.csv")))){
            stats.println("round,reference,candidate,metric,n,reference_mean,candidate_mean,ref_minus_candidate_mean,saved_pct,reference_median,candidate_median,paired_median,lower,higher,tied,bootstrap_mean_lo,bootstrap_mean_hi");
            pairs.println("block,round,reference,candidate,metric,reference_value,candidate_value,ref_minus_candidate");
            for(int round=1;round<=2;round++)for(var c:comparisons)for(int col=0;col<columns.length;col++){
                String metric=columns[col];
                if(!metric.matches(".*(_ms|_bytes|_pct|_gc_count|_classes)$|voxel_readUs"))continue;
                int n=blocks.size(),i=0,lo=0,hi=0;
                double[] a=new double[n],b=new double[n],delta=new double[n];
                for(int k:blocks){
                    var one=data.get(new Key(k,round,c.reference))[col];
                    var two=data.get(new Key(k,round,c.candidate))[col];
                    if(one.isEmpty()||two.isEmpty())continue;
                    a[i]=Double.parseDouble(one);b[i]=Double.parseDouble(two);
                    require(Double.isFinite(a[i])&&Double.isFinite(b[i]),"Missing value");
                    delta[i]=a[i]-b[i];
                    if(delta[i]>0)lo++;
                    if(delta[i]<0)hi++;
                    i++;
                }
                if(i!=n)continue; // e.g. mod warnings omitted below their reporting threshold
                int pos=0;
                for(int k:blocks){
                    pairs.println(k+","+round+","+c.reference+","+c.candidate+","+metric+","+fmt(a[pos])+","+fmt(b[pos])+","+fmt(delta[pos]));
                    pos++;
                }
                Bounds interval=bootstrap(delta);
                double baseline=mean(a);
                stats.println(round+","+c.reference+","+c.candidate+","+metric+","+n+","+fmt(baseline)+","+fmt(mean(b))+","
                        +fmt(mean(delta))+","+(baseline>0?fmt(100*mean(delta)/baseline):"")+","+fmt(median(a))+","+fmt(median(b))+","
                        +fmt(median(delta))+","+lo+","+hi+","+(n-lo-hi)+","+fmt(interval.lo)+","+fmt(interval.hi));
            }
            if(stats.checkError()||pairs.checkError())throw new IOException("Output failure");
        }
        System.out.println("blocks="+blocks.size()+" processes="+data.size()+" versions="+versions);
    }
    public static void main(String[] args)throws Exception{
        if(args.length==0){
            require(median(new double[]{1,2,99,5})==3.5,"Even median");
            require(median(new double[]{-1,4,3})==3,"Odd median");
            require(bootstrap(new double[]{4,4,4,4,4,4}).equals(new Bounds(4,4)),"Constant");
            var symmetric=bootstrap(new double[]{1,0,-1,2,0,-2});
            require(symmetric.lo<0 && Math.abs(symmetric.lo+symmetric.hi)<1e-10,"Symmetric interval");
            require(bootstrap(new double[]{4,4,4,4,4,4,4,4}).equals(new Bounds(4,4)),"Monte Carlo constant");
            System.out.println("Paired summaries self-test passed");
        }else for(String dir:args)analyze(Path.of(dir));
    }
}
