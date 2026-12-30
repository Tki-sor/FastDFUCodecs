package fastdfuprobe.atm;

import java.lang.management.ManagementFactory;

final class CheckAfterGc {
    static Object hold;
    public static void main(String[] args) {
        var old=ManagementFactory.getGarbageCollectorMXBeans().stream().filter(g->g.getName().equals("G1 Old Generation"))
                .findFirst().orElseThrow();
        boolean want=Boolean.parseBoolean(args[0]);
        long count=old.getCollectionCount();
        hold=new byte[6<<20];
        String value=AtmAfterGc.capture();
        if(want){
            if(!value.matches("retained complete=1 heap=\\d+ committed=\\d+ nonheap=\\d+ metaspace=\\d+ classes=\\d+ pause=\\d+ end=\\d+")||
                    old.getCollectionCount()!=count+1||Long.parseLong(value.split(" ")[2].split("=")[1])<(6<<20))
                throw new AssertionError(value);
        }else if(!value.equals("retained complete=0")||old.getCollectionCount()!=count)throw new AssertionError(value);
        System.out.println("jdk="+Runtime.version().feature()+" expected="+want+" "+value);
    }
}
