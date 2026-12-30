package dev.fastdfu;

import java.util.function.Function;
import java.util.function.Supplier;

/** One holder per broadcast invocation. Each slot starts a new memoization scope. */
public final class MenuCopy implements Supplier<Object> {
    private Object source;
    private Function<Object,Object> copy;
    private Object value;

    public void begin(Object source,Function<Object,Object> copy){
        if(Options.DIAGNOSTICS)Stats.MENU_SLOT.hit();
        this.source=source;
        this.copy=copy;
        value=null;
    }

    @Override public Object get(){
        var operation=copy;
        if(operation!=null){
            // Keep the operation available for a retry if the copy throws.
            value=operation.apply(source);
            source=null;
            copy=null;
        }
        return value;
    }
}
