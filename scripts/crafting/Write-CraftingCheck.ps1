# Attach a local sidecar only to the independent post-check probe. The 0.1.8 observer remains byte-identical.
param([Parameter(Mandatory)][string]$OutputDirectory)
$ErrorActionPreference='Stop'
$src=(Get-Item -LiteralPath "$PSScriptRoot/..").FullName
$staged=(Get-Item -LiteralPath $OutputDirectory).FullName
$utf8=[Text.UTF8Encoding]::new($false)
function Get-FdjText([string]$file) {
    [IO.File]::ReadAllText((Get-Item -LiteralPath $file).FullName).Replace("`r`n","`n")
}
function Set-FdjAnchor([string]$body,[string]$anchor,[string]$replacement) {
    $at=$body.IndexOf($anchor,[StringComparison]::Ordinal)
    if($at -lt 0 -or $at -ne $body.LastIndexOf($anchor,[StringComparison]::Ordinal)){
        throw "Expected one fixture anchor at $anchor"
    }
    $body.Replace($anchor,$replacement)
}
$body=Get-FdjText "$src/AtmRecipeCheck.java"
$digest=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($utf8.GetBytes($body)))
if($digest -cne '57AD2BB603BE2B9BCA86529C80F7F84BB010B5740739E3220795CC0347705438'){
    throw 'Review the changed AtmRecipeCheck implementation before attaching diagnostics'
}
if(!(Get-FdjText "$src/AtmProbe.java").Contains('log("done"); hooks(); mc.stop();')){
    throw 'Expected post-timing probe boundary'
}
$body=Set-FdjAnchor $body 'Inventory() throws ReflectiveOperationException, NoSuchAlgorithmException {' @'
private final CraftingTrace trace;
        Inventory(CraftingTrace trace) throws ReflectiveOperationException, NoSuchAlgorithmException {
            this.trace=trace;
'@
$body=Set-FdjAnchor $body 'void inspectRecipes(Map<?,?> data) throws IllegalAccessException {' 'void inspectRecipes(Map<?,?> data) throws IllegalAccessException, java.io.IOException {'
$body=Set-FdjAnchor $body 'void inspectRole(String role,Object map) throws IllegalAccessException {' 'void inspectRole(String role,Object map) throws IllegalAccessException, java.io.IOException {'
$body=Set-FdjAnchor $body 'String run() throws ReflectiveOperationException {' 'String run() throws ReflectiveOperationException, java.io.IOException {'
$body=Set-FdjAnchor $body 'for (String key:ids) put(sample.ids,key);' @'
for (String key:ids) put(sample.ids,key);
                    if (sample==samples.get(CraftingTrace.TYPE)) trace.records(ids);
'@
$body=Set-FdjAnchor $body 'boolean selected=sample!=null && kind.getKey()==vanilla;' @'
boolean selected=sample!=null && kind.getKey()==vanilla;
                    boolean crafting=selected && sample==samples.get(CraftingTrace.TYPE);
                    if(crafting) trace.row(role);
'@
$body=Set-FdjAnchor $body 'for(String recipe:ids)put(digest,recipe);' @'
for(String recipe:ids)put(digest,recipe);
                        if(crafting) trace.item(item,ids);
'@
$body=Set-FdjAnchor $body 'try { return new Inventory().run(); }' @'
try (CraftingTrace trace=CraftingTrace.open()) {
            String report=new Inventory(trace).run();
            trace.finish();
            return report;
        }
        catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
'@
[IO.File]::WriteAllText("$staged/AtmRecipeCheck.java",$body,$utf8)
