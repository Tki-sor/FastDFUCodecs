package dev.fastdfu;
import java.util.BitSet;

/** Only for verified plain bit grids and a filled one-cell right operand. */
public final class GridRuns {
    private GridRuns() {}
    public static boolean addUnit(int x, int y, int z, int[] map, int ax, int ay, int az, BitSet a,
                                  int bx, int by, int bz, BitSet b, BitSet result, int[] bounds) {
        if (bx!=1 || by!=1 || bz!=1 || b==null || b.getClass()!=BitSet.class || b.length()!=1
                || a==null || a.getClass()!=BitSet.class || result==null || result.getClass()!=BitSet.class
                || !result.isEmpty() || a==result || b==result
                || x<1 || y<1 || z<1 || x>512 || y>512 || z>512
                || ax<1 || ay<1 || az<1 || ax>512 || ay>512 || az>512
                || x*y*z<1024 || x*y*z>(1<<20) || ax*ay*az>(1<<20) || a.length()>ax*ay*az
                || map==null || map.length!=2*(x+y+z) || bounds==null || bounds.length!=6) return false;
        int offset=2*(x+y), b0=z, b1=0;
        boolean direct=(az==z);
        // Monotone left map, and all right Z positions must form one interval.
        for (int i=0; i<z; i++) {
            int p=offset+2*i, v=map[p];
            if (i>0 && v<map[p-2]) return false;
            if (v!=i) direct=false;
            if (map[p+1]==0) {
                if (b1>0 && b1!=i) return false;
                if (b0==z) b0=i;
                b1=i+1;
            }
        }
        int[] inverse=null;
        if (!direct) {
            inverse=new int[az+1];
            int t=0;
            for (int k=0; k<=az; k++) {
                while (t<z && map[offset+2*t]<k) t++;
                inverse[k]=t;
            }
        }
        // Reuse a previously found run across consecutive rows, including
        // long spans of all-zero or all-one cells. Only the local call owns it.
        int lo=-1, start=-1, end=-1, dest=0;
        for (int i=0; i<x; i++) {
            int l=map[2*i], base=l>=0 && l<ax ? l*ay : -1;
            boolean right=b1>0 && map[2*i+1]==0;
            for (int j=0; j<y; j++,dest+=z) {
                int p=2*(x+j), m=map[p], first=z, last=0;
                if (right && map[p+1]==0) {
                    result.set(dest+b0,dest+b1);
                    first=b0;
                    last=b1;
                }
                if (base>=0 && m>=0 && m<ay && last-first!=z) {
                    int row=(base+m)*az, stop=row+az;
                    int at=row;
                    while (at<stop) {
                        if (at<lo || at>=end) {
                            lo=at;
                            start=a.nextSetBit(at);
                            if (start<0) start=Integer.MAX_VALUE;
                            end=start==Integer.MAX_VALUE ? start : a.nextClearBit(start);
                        }
                        if (start>=stop) break;
                        int u=Math.max(start,at)-row, v=Math.min(end,stop)-row;
                        at=end;
                        if (inverse!=null) {u=inverse[u];v=inverse[v];}
                        if (u<v) {
                            result.set(dest+u,dest+v);
                            first=Math.min(first,u);
                            last=Math.max(last,v);
                        }
                    }
                }
                if (last>0) {
                    bounds[0]=Math.min(bounds[0],i);
                    bounds[1]=Math.min(bounds[1],j);
                    bounds[2]=Math.min(bounds[2],first);
                    bounds[3]=Math.max(bounds[3],i);
                    bounds[4]=Math.max(bounds[4],j);
                    bounds[5]=Math.max(bounds[5],last-1);
                }
            }
        }
        return true;
    }
}
