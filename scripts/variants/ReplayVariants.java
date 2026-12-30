import java.io.*;
import java.nio.file.*;
import java.util.*;

final class ReplayVariants {
    record Schema(int width, int[] lens, int sum) {}
    record Trial(Schema[] rows, int[] visits, long hits, long hitChars, long builds, long builtChars) {}
    record Budget(int maxGroup,int groups,int slots,int chars) {
    }
    private static int checked(int n,int min,int max)throws IOException{
        if(n<min||n>max)throw new IOException("Invalid size");
        return n;
    }
    private static Trial read(Path src)throws IOException{
        try(var in=new DataInputStream(new BufferedInputStream(Files.newInputStream(src)))){
            checked(in.readInt(),0x4d565431,0x4d565431);
            var rows=new Schema[checked(in.readInt(),1,1<<18)];
            var events=new int[checked(in.readInt(),1,1<<20)];
            long hits=in.readLong(),hitChars=in.readLong(),builds=in.readLong(),builtChars=in.readLong();
            int budget=8<<20;
            for(int i=0;i<rows.length;i++){
                int n=checked(in.readInt(),0,budget),w=checked(in.readInt(),0,1024);
                budget-=n;
                int[] data=new int[n];int sum=0;
                for(int j=0;j<n;j++)sum=Math.addExact(sum,data[j]=checked(in.readInt(),0,1<<20));
                rows[i]=new Schema(w,data,sum);
            }
            for(int i=0;i<events.length;i++)events[i]=checked(in.readInt(),0,rows.length-1);
            checked(in.readInt(),0x4d565431,0x4d565431);
            if(in.read()!=-1)throw new IOException("Trailing data");
            return new Trial(rows,events,hits,hitChars,builds,builtChars);
        }
    }
    private static void run(Trial trace,Budget limit,Budget observed,PrintWriter out,boolean reverse){
        int slots=limit.slots,chars=limit.chars,schemas=0;
        int[] count=new int[trace.rows.length],cost=new int[count.length];
        Arrays.fill(count,-1);
        long total=0,hits=0,volume=0,credit=0,oversize=0,full=0,capped=0,partial=0,unpaid=0;
        for(int step=0;step<trace.visits.length;step++){
            int i=trace.visits[reverse?trace.visits.length-1-step:step];
            var s=trace.rows[i];int size=s.lens.length;
            total+=size;volume+=s.sum;
            if(size==0||size>limit.maxGroup||s.width>32){oversize+=size;continue;}
            if(count[i]>=0){
                // The first visit consumes all individually affordable strings.
                // The character budget only decreases, so none can become eligible later.
                hits+=count[i];credit+=cost[i];
                unpaid+=size-count[i];
                continue;
            }
            if(size>slots){full+=size;continue;}
            if(schemas>=limit.groups){capped+=size;continue;}
            if(chars<=0){unpaid+=size;continue;}
            schemas++;
            slots-=size;
            if(s.sum<=chars){
                count[i]=size;cost[i]=s.sum;chars-=s.sum;
            }else{
                count[i]=0;partial++;
                for(int len:s.lens)if(len<=chars){count[i]++;cost[i]+=len;chars-=len;}
            }
        }
        boolean base=limit.equals(observed)&&!reverse;
        if(base&&(trace.hits!=hits||trace.builds!=total-hits||trace.hitChars!=credit||trace.builtChars!=volume-credit))
            throw new AssertionError("Observer mismatch: "+trace.hits+"/"+hits+" "+trace.builds+"/"+(total-hits)+
                    " "+trace.hitChars+"/"+credit+" "+trace.builtChars+"/"+(volume-credit));
        out.printf(Locale.ROOT,"%b,%b,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d%n",
                base,reverse,limit.maxGroup,limit.groups,limit.slots,limit.chars,schemas,limit.slots-slots,
                limit.chars-chars,total,hits,total-hits,credit,volume-credit,oversize,full,capped,partial,unpaid,trace.rows.length);
    }
    public static void main(String[] args)throws Exception{
        if(args.length!=3 || !(args[2].equals("8") || args[2].equals("16")))
            throw new IllegalArgumentException("trace.bin output.csv measured_capacity_in_Mi_characters (8 or 16)");
        var observed=new Budget(16384,2048,262144,Integer.parseInt(args[2])<<20);
        var t=read(Path.of(args[0]));
        try(var out=new PrintWriter(Files.newBufferedWriter(Path.of(args[1]),StandardOpenOption.CREATE_NEW))){
            out.println("reference,reverse,max_group,groups,slots,chars,groups_used,slots_used,chars_used,total,hits,builds,chars_hit,chars_built,large_rows,full_slots,full_groups,partial_groups,no_space,distinct");
            for(boolean reverse:new boolean[]{false,true})for(int group:new int[]{512,1024,2048,4096,8192,16384,32768,65536})
                for(int schemas:new int[]{2048,4096})for(int slots:new int[]{65536,131072,262144,524288})
                    for(int mb:new int[]{2,4,8,12,16,24,32,64})
                        run(t,new Budget(group,schemas,slots,mb<<20),observed,out,reverse);
            if(out.checkError())throw new IOException("Write failure");
        }
        System.out.printf(Locale.ROOT,"calls=%d groups=%d rows=%d hits=%d builds=%d built_chars=%d mismatches=0%n",
                t.visits.length,t.rows.length,t.hits+t.builds,t.hits,t.builds,t.builtChars);
    }
}
