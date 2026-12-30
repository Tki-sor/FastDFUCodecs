package dev.fastdfu;

import java.io.*;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.CRC32C;
import java.util.zip.CheckedOutputStream;

/** Diagnostic build only. One file per table. No registry IDs, names or game objects. */
final class ArenaTrace {
    static final int MAGIC=0x46415231;
    private static final AtomicInteger serial=new AtomicInteger();
    private static final ArrayList<ArenaTrace> open=new ArrayList<>();
    static {
        // The trace does not point back to a table, its owner or the world.
        // Flush the small tails serially instead of starting 32+ native
        // threads alongside all of the game's shutdown hooks.
        Runtime.getRuntime().addShutdownHook(new Thread(null,ArenaTrace::finishAll,"fastdfu-arena-trace",0,false));
    }
    private static void finishAll(){
        UncheckedIOException failure=null;
        synchronized(open){
            for(var trace:open){
                try { trace.finish(); }
                catch(UncheckedIOException ex){
                    if(failure==null)failure=ex;
                    else failure.addSuppressed(ex);
                }
            }
        }
        if(failure!=null)throw failure;
    }
    private final CRC32C crc=new CRC32C();
    private final OutputStream raw;
    private final DataOutputStream out;
    private final int capacity;
    private final ByteBuffer pending=ByteBuffer.allocate(5*16384);
    private long marks;

    ArenaTrace(int length,int items,int words) {
        if(!Boolean.getBoolean("atmtiming.observe") || !Options.VERIFY_RECIPE_ARENA)
            throw new IllegalStateException("Use a dedicated arena diagnostic client");
        capacity=length;
        try {
            Path dest=Path.of(String.format(java.util.Locale.ROOT,"arena-%04d.far",serial.incrementAndGet()));
            raw=Files.newOutputStream(dest,StandardOpenOption.CREATE_NEW);
            out=new DataOutputStream(new CheckedOutputStream(raw,crc));
            out.writeInt(MAGIC);
            out.writeInt(length);
            out.writeInt(items);
            out.writeInt(words);
            out.writeLong(ManagementFactory.getRuntimeMXBean().getUptime());
            synchronized(open){open.add(this);}
        }catch(IOException ex){throw new UncheckedIOException(ex);}
    }
    void collect(int index,long mask){
        if(index<0||index>=capacity||Long.bitCount(mask)!=1)throw new AssertionError("Invalid index or mask");
        if(!pending.hasRemaining())flush();
        pending.putInt(index).put((byte)Long.numberOfTrailingZeros(mask));
        marks++;
    }
    private void flush(){
        try {
            out.write(pending.array(),0,pending.position());
            pending.clear();
        } catch(IOException ex){throw new UncheckedIOException(ex);}
    }
    private void finish(){
        flush();
        try(var footer=new DataOutputStream(raw)){
            out.writeLong(marks);
            out.flush();
            footer.writeInt((int)crc.getValue());
            footer.writeInt(MAGIC);
        } catch(IOException ex){throw new UncheckedIOException(ex);}
    }
}
