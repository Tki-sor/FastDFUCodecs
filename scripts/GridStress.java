import java.util.*;
import dev.fastdfu.GridRuns;
public final class GridStress {
    static Random rng=new Random(0x1926c3cdbdL);
    static final int MAX=Integer.MAX_VALUE, MIN=Integer.MIN_VALUE;
    static int[] empty(){return new int[]{MAX,MAX,MAX,MIN,MIN,MIN};}
    static int varied(int n){
        return switch(rng.nextInt(8)){case 0->MAX;case 1->MIN;case 2->-1;case 3->n;default->rng.nextInt(n);};
    }
    static boolean inside(int a,int b,int c,int x,int y,int z,BitSet set){
        return a>=0&&b>=0&&c>=0&&a<x&&b<y&&c<z&&set.get((a*y+b)*z+c);
    }
    static void check(boolean yes){if(!yes)throw new AssertionError();}
    static int eligible,declined;
    static void trial(int id){
        int x=4+rng.nextInt(11),y=4+rng.nextInt(11),z=1+rng.nextInt(96);
        int ax=1+rng.nextInt(20),ay=1+rng.nextInt(20),az=id%3==0?z:1+rng.nextInt(99);
        if(id%83==0){x=2;y=2;z=512;az=512;}
        int[] map=new int[2*(x+y+z)];
        for(int i=0;i<x+y;i++){map[2*i]=varied(i<x?ax:ay);map[2*i+1]=rng.nextInt(2)==0?0:varied(1);}
        int[] zs=new int[z];
        for(int i=0;i<z;i++)zs[i]=id%3==0?i:varied(az);
        Arrays.sort(zs);
        int low=rng.nextInt(z+1),high=low+rng.nextInt(z+1-low);
        for(int i=0;i<z;i++){int p=2*(x+y+i);map[p]=zs[i];map[p+1]=i<low?-1:i<high?0:1;}
        if(id%5==1&&z>=3){int p=2*(x+y);map[p+1]=0;map[p+3]=1;map[p+5]=0;}
        if(id%5==2&&z>=3){int p=2*(x+y);map[p]=MAX;map[p+2]=MIN;}
        BitSet a=new BitSet(),b=new BitSet(),got=new BitSet(),expected=new BitSet();
        if(id%7!=2)b.set(0);
        int size=ax*ay*az;
        switch(id%8){
            case 0->{}
            case 1->a.set(0,size);
            case 2->a.set(rng.nextInt(size));
            case 3->a.set(size/5,4*size/5);
            default->{byte[] bytes=new byte[(size+7)/8];rng.nextBytes(bytes);a=BitSet.valueOf(bytes);a.clear(size,size+8);}
        }
        int[] bounds=empty(),limits=empty();
        var beforeA=(BitSet)a.clone();var beforeB=(BitSet)b.clone();var beforeMap=map.clone();
        boolean accepted=GridRuns.addUnit(x,y,z,map,ax,ay,az,a,1,1,1,b,got,bounds);
        check(beforeA.equals(a)&&beforeB.equals(b)&&Arrays.equals(beforeMap,map));
        boolean ok=x*y*z>=1024&&b.get(0)&&!(z>=3&&(id%5==1||id%5==2));
        check(accepted==ok);
        if(!accepted){check(got.isEmpty()&&Arrays.equals(bounds,limits));declined++;return;}
        eligible++;
        int t=0;
        for(int i=0;i<x;i++)for(int j=0;j<y;j++)for(int k=0;k<z;k++,t++){
            int p=2*i,q=2*(x+j),r=2*(x+y+k);
            if(inside(map[p],map[q],map[r],ax,ay,az,a)|inside(map[p+1],map[q+1],map[r+1],1,1,1,b)){
                expected.set(t);limits[0]=Math.min(limits[0],i);limits[1]=Math.min(limits[1],j);limits[2]=Math.min(limits[2],k);
                limits[3]=Math.max(limits[3],i);limits[4]=Math.max(limits[4],j);limits[5]=Math.max(limits[5],k);
            }
        }
        check(expected.equals(got)&&Arrays.equals(limits,bounds));
    }
    static int refused;
    static void refuse(int x,int y,int z,int[] map,BitSet a,BitSet b,BitSet out,int[] bounds){
        var state=(BitSet)out.clone();
        int[] limit=bounds.clone();
        check(!GridRuns.addUnit(x,y,z,map,x,y,z,a,1,1,1,b,out,bounds));
        check(state.equals(out)&&Arrays.equals(limit,bounds));
        refused++;
    }
    static void edges(){
        var empty=new BitSet();
        var bit=new BitSet();bit.set(0);
        var child=new BitSet(){};
        var oversized=new BitSet();oversized.set(1024);
        int[] map=new int[2*(8+8+16)];
        refuse(8,8,16,map,empty,bit,empty,empty());
        refuse(8,8,16,map,empty,bit,bit,empty());
        refuse(8,8,16,map,child,bit,new BitSet(),empty());
        refuse(8,8,16,map,empty,bit,child,empty());
        child.set(0);
        refuse(8,8,16,map,empty,child,new BitSet(),empty());
        refuse(8,8,16,map,oversized,bit,new BitSet(),empty());
        refuse(8,8,16,map,empty,bit,oversized,empty());
        refuse(8,8,16,map,empty,bit,new BitSet(),new int[5]);
        refuse(8,8,16,Arrays.copyOf(map,63),empty,bit,new BitSet(),empty());
        refuse(8,8,16,Arrays.copyOf(map,65),empty,bit,new BitSet(),empty());
        refuse(64,64,257,new int[2*(64+64+257)],empty,bit,new BitSet(),empty());
        refuse(4,4,513,new int[2*(4+4+513)],empty,bit,new BitSet(),empty());
        int[] bounds=empty();
        var full=new BitSet();
        check(GridRuns.addUnit(64,64,256,new int[2*(64+64+256)],64,64,256,empty,1,1,1,bit,full,bounds));
        check(full.cardinality()==(1<<20)&&Arrays.equals(bounds,new int[]{0,0,0,63,63,255}));
    }
    public static void main(String[] args){
        var axes=new dev.fastdfu.JoinAxes(3);
        if(axes.accept(0,0,Integer.MIN_VALUE)||axes.complete(Integer.MIN_VALUE)
                ||!axes.accept(0,0,0)||axes.accept(0,0,Integer.MIN_VALUE+1)||!axes.complete(1))
            throw new AssertionError("Wrapped merger index");
        edges();
        System.out.println("invalid_grids_declined="+refused+" max_grid=1048576");
        for(int i=0;i<12000;i++){try{trial(i);}catch(Throwable failure){throw new AssertionError("i="+i,failure);}}
        System.out.printf("jdk=%d random=12000 specialized=%d declined=%d mismatches=0%n",Runtime.version().feature(),eligible,declined);
    }
}
