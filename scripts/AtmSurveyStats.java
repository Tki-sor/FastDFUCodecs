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
    // For sensitivity to any one launch block. Retain every block in the headline result.
    static Bounds leaveOneOut(double[] x){
        if(x.length<3)return new Bounds(Double.NaN,Double.NaN);
        double total=Arrays.stream(x).sum();
        double min=Arrays.stream(x).min().orElseThrow();
        double max=Arrays.stream(x).max().orElseThrow();
        return new Bounds((total-max)/(x.length-1),(total-min)/(x.length-1));
    }
    static double mad(double[] x){
        double m=median(x);
        return median(Arrays.stream(x).map(v->Math.abs(v-m)).toArray());
    }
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
    // Keep long runs auditable across changes in machine load. Report fixed
    // schedule cycles in block order. Never trim or reweight the main result.
    static void writeCycles(PrintWriter out,int[] blocks,int period,int round,Comparison c,String metric,
                       double[] a,double[] b,double[] delta){
        for(int from=0;from<blocks.length;){
            int cycle=(blocks[from]-1)/period, to=from;
            int lower=0,higher=0;
            while(to<blocks.length && (blocks[to]-1)/period==cycle){
                if(delta[to]>0)lower++;
                if(delta[to]<0)higher++;
                to++;
            }
            int n=to-from;
            double x=Arrays.stream(a,from,to).average().orElseThrow();
            double y=Arrays.stream(b,from,to).average().orElseThrow();
            var d=Arrays.copyOfRange(delta,from,to);
            out.println((cycle+1)+","+period+","+blocks[from]+","+blocks[to-1]+","+n+","+(n==period)+","
                    +round+","+c.reference+","+c.candidate+","+metric+","+fmt(x)+","+fmt(y)+","+fmt(mean(d))+","
                    +(x>0?fmt(100*mean(d)/x):"")+","+fmt(median(d))+","+lower+","+higher+","+(n-lower-higher));
            from=to;
        }
    }
    static Set<Key> flagged(Path file,Set<Key> expected) throws IOException {
        var input=Files.readAllLines(file);
        var names=List.of(fields(input.getFirst()));
        int b=names.indexOf("block"),r=names.indexOf("round"),v=names.indexOf("version"),i=names.indexOf("sync_issue");
        require(b>=0&&r>=0&&v>=0&&i>=0&&new HashSet<>(names).size()==names.size(),"Issue columns");
        var keys=new HashSet<Key>();
        var issues=new HashSet<Key>();
        for(String line:input.subList(1,input.size())){
            var x=fields(line);
            require(x.length==names.size()&&(x[i].equals("0")||x[i].equals("1")),"Issue row");
            Key key=new Key(Integer.parseInt(x[b]),Integer.parseInt(x[r]),x[v]);
            require(keys.add(key),"Duplicate issue row");
            if(x[i].equals("1"))issues.add(key);
        }
        require(keys.equals(expected),"Different trial and issue populations");
        return issues;
    }
    // Secondary analysis only. If either JVM reported a sync failure, set
    // aside the entire pair for this comparison, including its good half.
    // The original tables retain every measured JVM, including slow runs.
    static void writeSync(PrintWriter out,Set<Key> issues,int[] blocks,int round,Comparison c,String metric,
                          double[] a,double[] b,double[] delta){
        int left=0,right=0,n=0,lower=0;
        double x=0,y=0;
        double[] d=new double[blocks.length];
        for(int j=0;j<blocks.length;j++){
            boolean one=issues.contains(new Key(blocks[j],round,c.reference));
            boolean two=issues.contains(new Key(blocks[j],round,c.candidate));
            if(one)left++;
            if(two)right++;
            if(one||two)continue;
            x+=a[j];y+=b[j];
            if(delta[j]>0)lower++;
            d[n++]=delta[j];
        }
        out.print(round+","+c.reference+","+c.candidate+","+metric+","+blocks.length+","+left+","+right+","
                +(blocks.length-n)+","+n+","+fmt(mean(delta))+",");
        if(n==0){out.println(",,,,,,,");return;}
        d=Arrays.copyOf(d,n);
        Bounds ci=bootstrap(d);
        out.println(fmt(x/n)+","+fmt(y/n)+","+fmt(mean(d))+","+(x>0?fmt(100*(x-y)/x):"")+","
                +fmt(median(d))+","+lower+","+fmt(ci.lo)+","+fmt(ci.hi));
    }
    static void analyze(Path root,boolean checkIssues) throws IOException {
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
            arms=versions.contains("prefixes")?List.of("0.1.8","opcodes","prefixes"):List.of(base,"opcodes");
            for(String arm:arms)require(digest.get(arm).equals(digest.get(base)),"Companion mod changed");
        }else if(versions.contains("0.1.9")||versions.contains("0.1.10")){
            String before=versions.contains("0.1.10")?"0.1.9":"0.1.8";
            String current=versions.contains("0.1.10")?"0.1.10":"0.1.9";
            arms=versions.contains("none")?List.of("none",before,current):List.of(before,current);
            if(versions.contains("none"))require("none".equals(digest.get("none")),"Missing baseline");
            require(digest.get(before)!=null && digest.get(current)!=null && !digest.get(before).equals(digest.get(current)),"Missing distinct control");
        }else{
            arms=versions.contains("0.1.8")?List.of("none","0.1.6","0.1.7","0.1.8"):List.of("none","0.1.6","0.1.7");
            require("none".equals(digest.get("none")),"Missing baseline");
        }
        require(versions.equals(Set.copyOf(arms)),"Unexpected survey versions");
        require(data.size()==blocks.size()*versions.size()*2,"Incomplete blocks");
        var issues=checkIssues?flagged(root.resolve("issues.csv"),data.keySet()):Set.<Key>of();
        var comparisons=new ArrayList<Comparison>();
        for(int i=0;i<arms.size();i++)for(int j=i+1;j<arms.size();j++)
            comparisons.add(new Comparison(arms.get(i),arms.get(j)));
        int period=arms.size()==3?6:arms.size();
        int[] ordered=blocks.stream().mapToInt(Integer::intValue).toArray();
        try(var stats=new PrintWriter(Files.newBufferedWriter(root.resolve("summary.csv")));
            var sync=new PrintWriter(checkIssues?Files.newBufferedWriter(root.resolve("sync-sensitivity.csv")):Writer.nullWriter());
            var cycles=new PrintWriter(Files.newBufferedWriter(root.resolve("cycles.csv")));
            var pairs=new PrintWriter(Files.newBufferedWriter(root.resolve("pairs.csv")))){
            stats.println("round,reference,candidate,metric,n,reference_mean,candidate_mean,ref_minus_candidate_mean,saved_pct,reference_median,candidate_median,paired_median,lower,higher,tied,bootstrap_mean_lo,bootstrap_mean_hi,paired_mad,leave_one_out_min,leave_one_out_max");
            pairs.println("block,round,reference,candidate,metric,reference_value,candidate_value,ref_minus_candidate");
            sync.println("round,reference,candidate,metric,total_pairs,reference_issues,candidate_issues,excluded,kept,all_diff,reference_mean,candidate_mean,ref_minus_candidate_mean,saved_pct,paired_median,lower,bootstrap_mean_lo,bootstrap_mean_hi");
            cycles.println("cycle,period,first_block,last_block,n,complete,round,reference,candidate,metric,reference_mean,candidate_mean,ref_minus_candidate_mean,saved_pct,paired_median,lower,higher,tied");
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
                writeCycles(cycles,ordered,period,round,c,metric,a,b,delta);
                if(checkIssues && round==2 && switch(metric){
                    case "world_present_ms","entered_ms","reload_server_ms","reload_client_ms","request_to_client_ms",
                            "entry_allocated_bytes","reload_allocated_bytes","postcheck_heap_bytes",
                            "reload_peak_rss_bytes","entry_cpu_ms","reload_cpu_ms" -> true;
                    default -> false;
                })writeSync(sync,issues,ordered,round,c,metric,a,b,delta);
                int pos=0;
                for(int k:blocks){
                    pairs.println(k+","+round+","+c.reference+","+c.candidate+","+metric+","+fmt(a[pos])+","+fmt(b[pos])+","+fmt(delta[pos]));
                    pos++;
                }
                Bounds interval=bootstrap(delta);
                Bounds sensitivity=leaveOneOut(delta);
                double baseline=mean(a);
                stats.println(round+","+c.reference+","+c.candidate+","+metric+","+n+","+fmt(baseline)+","+fmt(mean(b))+","
                        +fmt(mean(delta))+","+(baseline>0?fmt(100*mean(delta)/baseline):"")+","+fmt(median(a))+","+fmt(median(b))+","
                        +fmt(median(delta))+","+lo+","+hi+","+(n-lo-hi)+","+fmt(interval.lo)+","+fmt(interval.hi)+","
                        +fmt(mad(delta))+","+fmt(sensitivity.lo)+","+fmt(sensitivity.hi));
            }
            if(stats.checkError()||pairs.checkError()||cycles.checkError()||sync.checkError())throw new IOException("Output failure");
        }
        System.out.println("blocks="+blocks.size()+" processes="+data.size()+" versions="+versions);
    }
    public static void main(String[] args)throws Exception{
        if(args.length==0){
            var check=new StringWriter();
            var bad=Set.of(new Key(1,2,"B"),new Key(2,2,"A"),new Key(2,2,"B"),new Key(3,1,"A"));
            writeSync(new PrintWriter(check),bad,new int[]{1,2,3},2,new Comparison("A","B"),"x",
                    new double[]{80,1,40},new double[]{1,100,20},new double[]{79,-99,20});
            require(check.toString().strip().equals("2,A,B,x,3,1,2,2,1,0.0000,40.0000,20.0000,20.0000,50.0000,20.0000,1,,"),"Keep complete pairs");
            check.getBuffer().setLength(0);
            writeSync(new PrintWriter(check),bad,new int[]{2},2,new Comparison("A","B"),"x",
                    new double[]{1},new double[]{2},new double[]{-1});
            require(fields(check.toString().strip()).length==18 && check.toString().startsWith("2,A,B,x,1,1,1,1,0,-1.0000,"),"No eligible pair");
            var text=new StringWriter();
            writeCycles(new PrintWriter(text),new int[]{1,2,4},2,1,new Comparison("A","B"),"demo_ms",
                    new double[]{9,3,3},new double[]{5,5,3},new double[]{4,-2,0});
            require(text.toString().lines().toList().equals(List.of(
                    "1,2,1,2,2,true,1,A,B,demo_ms,6.0000,5.0000,1.0000,16.6667,1.0000,1,1,0",
                    "2,2,4,4,1,false,1,A,B,demo_ms,3.0000,3.0000,0.0000,0.0000,0.0000,0,0,1")),
                    "Full and partial cycles");
            require(median(new double[]{1,2,99,5})==3.5,"Even median");
            require(median(new double[]{-1,4,3})==3,"Odd median");
            require(leaveOneOut(new double[]{1,1,1,-11}).equals(new Bounds(-3,1)),"Single slow block");
            require(Double.isNaN(leaveOneOut(new double[]{3,-4}).lo),"Too few blocks");
            require(mad(new double[]{-1,3,4,99})==2.5,"Unscaled median absolute deviation");
            require(bootstrap(new double[]{4,4,4,4,4,4}).equals(new Bounds(4,4)),"Constant");
            var symmetric=bootstrap(new double[]{1,0,-1,2,0,-2});
            require(symmetric.lo<0 && Math.abs(symmetric.lo+symmetric.hi)<1e-10,"Symmetric interval");
            require(bootstrap(new double[]{4,4,4,4,4,4,4,4}).equals(new Bounds(4,4)),"Monte Carlo constant");
            System.out.println("Paired summaries self-test passed");
        }else{
            boolean sync=args[0].equals("--issues");
            require(!sync||args.length>1,"Expected report folder");
            for(int i=sync?1:0;i<args.length;i++)analyze(Path.of(args[i]),sync);
        }
    }
}
