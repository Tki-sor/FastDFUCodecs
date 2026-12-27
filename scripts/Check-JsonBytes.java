import dev.fastdfu.JsonInput;

import java.io.*;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;

/**
 * java -cp <release.jar> scripts/Check-JsonBytes.java <mods-dir> [sample-limit]
 * Offline test using representative data files. Outputs no file names, contents or account data.
 */
class CheckJsonBytes {
    private static final long SEED=82561312L;
    private static final int LIMIT=65536;
    private static final class Source extends ByteArrayInputStream {
        int closes, reads, step;
        Source(byte[] data,int step) { super(data); this.step=step; }
        @Override public int read(byte[] out,int at,int n) {
            reads++;
            return super.read(out,at,Math.min(step,n));
        }
        @Override public int available(){return step%2==0?super.available():0;}
        @Override public void close(){closes++;}
    }
    static BufferedReader open(boolean compact,InputStream in) {
        return compact?JsonInput.open(in):new BufferedReader(new InputStreamReader(in,StandardCharsets.UTF_8),1024);
    }
    static String read(boolean compact,byte[] data,int step,int mode) throws Exception {
        Source input=new Source(data,step);
        var out=new StringBuilder();
        var r=open(compact,input);
        try(r){
            if(mode==0){
                var chars=new char[1027];
                int n;
                while((n=r.read(chars,3,1024))!=-1)out.append(chars,3,n);
            }else if(mode==1){
                int c;while((c=r.read())!=-1)out.append((char)c);
            }else{
                r.mark(data.length+8);
                for(int i=0;i<4;i++)r.read();
                r.reset();
                for(String s;(s=r.readLine())!=null;)out.append(s).append('\n');
            }
            check(r.read()==-1);
        }
        r.close();
        check(input.closes==1);
        try { r.read();throw new AssertionError("Read after close"); } catch(IOException expected){}
        return out.toString();
    }
    static void check(boolean ok){if(!ok)throw new AssertionError("JSON reader difference");}
    static void edgeTests() throws Exception {
        var rng=new Random(SEED);
        int n=0;
        for(int i=0;i<4096;i++){
            int step=1+rng.nextInt(36);
            byte[] data;
            if(i<256)data=new byte[]{(byte)i};
            else if(i<512)data=("a".repeat(1000+i%64)+"🧊中文好\r\n".repeat(i%51)+"\r末尾")
                    .getBytes(StandardCharsets.UTF_8);
            else if(i<640)data=Arrays.copyOf("🌎地球".getBytes(StandardCharsets.UTF_8),i%13);
            else {data=new byte[rng.nextInt(2512)];rng.nextBytes(data);}
            int mode=i%3;
            String expected=read(false,data,step,mode);
            check(expected.equals(read(true,data,step,mode)));
            n++;
        }
        for(boolean compact:new boolean[]{false,true})for(int i=0;i<3;i++){
            int issue=i;
            class Faulty extends InputStream {
                int closed;
                public int read()throws IOException{throw new IOException("read fault");}
                public int read(byte[] b,int off,int len)throws IOException{
                    if(issue==0)return 0;
                    if(issue==1)throw new IOException("read fault");
                    return -1;
                }
                public void close()throws IOException{closed++;if(issue==2)throw new IOException("close fault");}
            }
            Faulty in=new Faulty();
            try(var r=open(compact,in)){r.read();}
            catch(IOException expected){
                check(in.closed==1);
                check(expected.getMessage().equals(switch(issue){
                    case 0->"Underlying input stream returned zero bytes";case 1->"read fault";default->"close fault";
                }));
                continue;
            }
            throw new AssertionError("Did not propagate IO failure");
        }
        System.out.println("differential="+n+" exceptional_cases=6 mismatches=0");
    }

    static List<byte[]> corpus(Path source,int limit) throws Exception {
        List<Path> files;
        try(var s=Files.list(source)){
            files=s.filter(p->p.getFileName().toString().endsWith(".jar")).sorted().toList();
        }
        var rng=new Random(SEED);
        int candidates=0;
        var sample=new ArrayList<byte[]>(limit);
        for(Path path:files)try(var zip=new ZipFile(path.toFile())){
            var all=zip.entries();
            while(all.hasMoreElements()){
                var entry=all.nextElement();
                var key=entry.getName();
                if(!key.startsWith("data/") || !key.endsWith(".json") || entry.getSize()<0 || entry.getSize()>LIMIT)continue;
                int which=candidates<limit?candidates:rng.nextInt(candidates+1);
                candidates++;
                if(which>=limit)continue;
                try(var in=zip.getInputStream(entry)){
                    byte[] data=in.readNBytes(LIMIT+1);check(data.length==entry.getSize());
                    if(which==sample.size())sample.add(data);else sample.set(which,data);
                }
            }
        }
        check(!sample.isEmpty());
        var digest=MessageDigest.getInstance("SHA-256");
        long bytes=0;
        for(var data:sample){
            bytes+=data.length;
            digest.update(data);
            digest.update((byte)0);
            check(read(false,data,Integer.MAX_VALUE,0).equals(read(true,data,Integer.MAX_VALUE,0)));
        }
        System.out.println("candidates="+candidates+" sample="+sample.size()+" bytes="+bytes+" seed="+SEED
                +" sha256="+HexFormat.of().formatHex(digest.digest())+" mismatches=0");
        return sample;
    }

    static long run(List<byte[]> sample,boolean compact,int pass) throws Exception {
        var bean=(com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
        char[] buf=new char[1024];
        long chars=0,sum=0,reads=0;
        long cpu=bean.getCurrentThreadCpuTime(),t=System.nanoTime(),alloc=bean.getCurrentThreadAllocatedBytes();
        for(var bytes:sample){
            Source input=new Source(bytes,Integer.MAX_VALUE-1);
            try(var reader=open(compact,input)){
                int n;
                while((n=reader.read(buf,0,buf.length))!=-1){
                    chars+=n;
                    for(int i=0;i<n;i++)sum=sum*31+buf[i];
                }
            }
            check(input.closes==1);
            reads+=input.reads;
        }
        long size=bean.getCurrentThreadAllocatedBytes()-alloc,dt=System.nanoTime()-t,used=bean.getCurrentThreadCpuTime()-cpu;
        if(pass>0)System.out.println("pass="+pass+" compact="+compact+" chars="+chars+" calls="+reads+" sum="+sum
                +" bytes="+size+" wall_us="+dt/1000+" cpu_us="+used/1000);
        return sum;
    }
    public static void main(String[] args)throws Exception{
        System.out.println("jdk="+Runtime.version().feature());
        edgeTests();
        if(args.length==0)return;
        var sample=corpus(Path.of(args[0]),args.length>1?Integer.parseInt(args[1]):16384);
        for(int pass=-1;pass<=6;pass++){
            boolean first=pass%2==0;
            check(run(sample,first,pass)==run(sample,!first,pass));
        }
    }
}
