import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/** Static source/call-routing checks over real source text. Extracted methods are not executed. */
public final class PowerGuardCallerTest {
 private static int passed, failed;
 private static void check(boolean ok,String name){if(ok)passed++;else failed++;System.out.println((ok?"PASS ":"FAIL ")+name);}
 public static void main(String[] args)throws Exception{
  if(args.length!=1)throw new IllegalArgumentException("PowerGuard.java path required");
  String source=new String(Files.readAllBytes(Paths.get(args[0])),StandardCharsets.UTF_8);
  String control=method(source,"void control()");
  String ui=method(source,"void uiCommand()");
  String evaluate=method(source,"void evaluate(String event,boolean reassert)");
  String start=method(source,"void start(boolean restoreOnly)");
  check(control.contains("evaluate(\"unhide\",true)"),"context-sync uses evaluate(unhide)");
  check(!control.contains("explicitResume(\"unhide\""),"context-sync does not use explicitResume(unhide)");
  check(ui.contains("else if(\"unhide\".equals(cmd))evaluate(\"unhide\",true)"),"UI unhide uses evaluate(unhide)");
  check(!ui.contains("explicitResume(\"unhide\""),"UI unhide does not use explicitResume(unhide)");
  check(ui.contains("explicitResume(\"user-open\",true)"),"UI user-open keeps explicit user path");
  check(evaluate.contains("else if(paused && policy.mayResume(now()))resumeQQ(false)"),"disabled-state resume is wrist/guard conditional");
  check(!evaluate.contains("else if(paused)resumeQQ(true)"),"disabled-state resume has no unconditional override");
  check(source.contains("version=5\\nenabled="),"PowerGuard status version is 5");
  int restore=start.indexOf("restorePersistedHideHold();");
  int restoreOnly=start.indexOf("if(restoreOnly)");
  check(restore>=0,"start restores persisted hide hold");
  check(restoreOnly>=0 && restore<restoreOnly,"persisted hold is restored before restoreOnly branch");
  check(start.indexOf("restorePersistedHideHold();",restore+1)<0,"persisted hold restore is not duplicated");
  System.out.println();
  System.out.println("passed="+passed+" failed="+failed);
  if(failed!=0)System.exit(1);
 }
 private static String method(String source,String signature){
  int at=source.indexOf(signature);
  if(at<0)throw new IllegalArgumentException("method missing: "+signature);
  int open=source.indexOf('{',at),depth=0;
  boolean string=false,escape=false,line=false,block=false;
  for(int i=open;i<source.length();i++){
   char c=source.charAt(i),n=i+1<source.length()?source.charAt(i+1):0;
   if(line){if(c=='\n')line=false;continue;}
   if(block){if(c=='*'&&n=='/'){block=false;i++;}continue;}
   if(string){if(escape)escape=false;else if(c=='\\')escape=true;else if(c=='\"')string=false;continue;}
   if(c=='/'&&n=='/'){line=true;i++;continue;}
   if(c=='/'&&n=='*'){block=true;i++;continue;}
   if(c=='\"'){string=true;continue;}
   if(c=='{')depth++;else if(c=='}'&&--depth==0)return source.substring(at,i+1);
  }
  throw new IllegalArgumentException("unterminated method: "+signature);
 }
}
