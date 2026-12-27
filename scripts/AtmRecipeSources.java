import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

/**
 * java scripts/AtmRecipeSources.java <survey-root> <direct-report-directory>
 * Correlate published recipe counts with server-side logs. No recipe identifiers, log
 * fragments, user or mod settings are emitted. Durations in KubeJS include other work.
 */
final class AtmRecipeSources {
    static final Pattern FOUND=Pattern.compile("\\[KubeJS Server/]: Found ([0-9,]+) recipes \\(skipped ([0-9,]+)\\)");
    static final Pattern CHANGES=Pattern.compile("\\[KubeJS Server/]: Added ([0-9,]+) recipes, removed ([0-9,]+) recipes, modified ([0-9,]+) recipes, with ([0-9,]+) failed recipes");
    static final Pattern LOADED=Pattern.compile("\\[net\\.minecraft\\.world\\.item\\.crafting\\.RecipeManager/]: Loaded (\\d+) recipes");
    static final Pattern SAVE=Pattern.compile("\\[Sawmill/]: Saving (\\d+) Sawmill Recipes to resource pack");
    static final Pattern GENERATE=Pattern.compile("\\[Sawmill/]: Generated Sawmill recipes in (\\d+) milliseconds");
    static final String REUSE="[Sawmill/]: Skipping Sawmill recipe generation as packs didn't change";
    static void check(boolean ok,String problem){if(!ok)throw new IllegalArgumentException(problem);}
    static int n(Matcher m,int index){return Integer.parseInt(m.group(index).replace(",",""));}
    record Found(int count,int skipped) {}
    record Change(int added,int removed,int modified,int failed) {}
    static final class Stats {
        List<Found> found=new ArrayList<>();
        List<Change> changes=new ArrayList<>();
        List<Integer> loaded=new ArrayList<>(),save=new ArrayList<>(),generations=new ArrayList<>();
        int reuse;
        void read(String line){
            if(line.contains("[KubeJS Server/]: ")){
                Matcher foundMatch=FOUND.matcher(line);
                if(foundMatch.find())found.add(new Found(n(foundMatch,1),n(foundMatch,2)));
                Matcher changed=CHANGES.matcher(line);
                if(changed.find())changes.add(new Change(n(changed,1),n(changed,2),n(changed,3),n(changed,4)));
            }else if(line.contains("[Sawmill/]: ")){
                if(line.contains(REUSE))reuse++;
                Matcher count=SAVE.matcher(line);
                if(count.find())save.add(n(count,1));
                Matcher time=GENERATE.matcher(line);
                if(time.find())generations.add(n(time,1));
            }else if(line.contains("RecipeManager/]: Loaded ")){
                Matcher total=LOADED.matcher(line);
                if(total.find())loaded.add(n(total,1));
            }
        }
        String report(String key,int client,int sawmill){
            check(found.size()==2 && changes.size()==2 && loaded.size()==2 && save.size()==1 && generations.size()==1,
                    "Missing, repeated or different recipe stages for "+key);
            Found a=found.get(0),b=found.get(1);
            var c=changes.get(0);var d=changes.get(1);
            int saved=save.getFirst(),entry=loaded.get(0),reload=loaded.get(1);
            return key+","+a.count+","+a.skipped+","+c.added+","+c.removed+","+c.modified+","+c.failed+","+entry+
                    ","+generations.getFirst()+","+saved+","+reuse+","+b.count+","+b.skipped+","+
                    d.added+","+d.removed+","+d.modified+","+d.failed+","+reload+","+client+","+sawmill+
                    ","+(entry-a.count-saved)+","+(b.count-a.count-saved)+","+(reload-entry)+","+(client-reload)+","+(sawmill-saved);
        }
    }
    public static void main(String[] args)throws Exception{
        if(args.length!=2)throw new IllegalArgumentException("Survey root and report directory required");
        var root=Path.of(args[0]);var dir=Path.of(args[1]);
        var rows=Files.readAllLines(dir.resolve("recipe-ids.csv"));
        check(rows.getFirst().equals("block,version,count,sawmill,other,all_sha256,other_sha256"),"Unexpected columns");
        var report=new ArrayList<String>();
        report.add("block,version,entry_found,entry_skipped,entry_added,entry_removed,entry_modified,entry_failed,entry_loaded,"+
                "sawmill_ms,sawmill_saved,sawmill_reuse,reload_found,reload_skipped,reload_added,reload_removed,reload_modified,"+
                "reload_failed,reload_loaded,client_count,client_sawmill,entry_residual,extra_reload_found,loaded_change,client_extra,sawmill_change");
        Set<String> seen=new HashSet<>();
        for(var row:rows.subList(1,rows.size())){
            var f=row.split(",",-1);
            check(f.length==7 && f[0].matches("[1-9][0-9]?") && f[1].matches("none|0\\.1\\.[0-9]+"),"Unexpected trial");
            String key=f[0]+","+f[1];
            check(seen.add(key),"Duplicate trial");
            var trial=root.resolve(f[0]+"-"+f[1]).resolve("trials/2");
            check(Files.isRegularFile(trial.resolve("complete")),"Incomplete trial");
            var counts=new Stats();
            try(var lines=Files.newBufferedReader(trial.resolve("latest.log"))){
                for(String line;(line=lines.readLine())!=null;)counts.read(line);
            }
            report.add(counts.report(key,Integer.parseInt(f[2]),Integer.parseInt(f[3])));
        }
        check(!seen.isEmpty(),"No trials");
        Files.write(dir.resolve("recipe-sources.csv"),report);
        System.out.println("Recipe sources checked for "+seen.size()+" sessions");
    }
}
