import dev.owornate.shared.PublicHideState;

/** Pure parser assertions; no Android framework, JUnit, device, or network. */
public final class PublicHideStateTest {
 private static int passed, failed;
 private static void eq(Object actual,Object expected,String name){
  boolean ok=expected.equals(actual);
  if(ok)passed++;else failed++;
  System.out.println((ok?"PASS ":"FAIL ")+name+" (expected="+expected+" actual="+actual+")");
 }
 public static void main(String[] args){
  validStates();
  malformedAndWrongIdentity();
  platformIndependentWireRules();
  System.out.println();
  System.out.println("passed="+passed+" failed="+failed);
  if(failed!=0)System.exit(1);
 }
 private static void platformIndependentWireRules(){
  String prefix="{\"version\":1,\"publisher\":\"dev.owornate.hide\",";
  eq(PublicHideState.parse(prefix+"\"state\":\"shown\",\"extra\":{\"items\":[null,true,false,-1.2e+3,\"ok\"]}}"),PublicHideState.State.SHOWN,"nested unknown field remains compatible");
  eq(PublicHideState.parse("{\"vers\\u0069on\":1,\"publisher\":\"dev.owornate.hide\",\"state\":\"shown\"}"),PublicHideState.State.SHOWN,"escaped unique key accepted");
  String[] invalid={
   prefix+"\"state\":\"hidden\",\"state\":\"shown\"}",
   prefix+"\"state\":\"hidden\",\"sta\\u0074e\":\"shown\"}",
   prefix+"\"state\":\"shown\",\"extra\":{\"x\":1,\"x\":2}}",
   "{version:1,publisher:'dev.owornate.hide',state:'shown'}",
   "{\"version\":0x1,\"publisher\":\"dev.owornate.hide\",\"state\":\"shown\"}",
   "{\"version\":01,\"publisher\":\"dev.owornate.hide\",\"state\":\"shown\"}",
   "{\"version\":1e0,\"publisher\":\"dev.owornate.hide\",\"state\":\"shown\"}",
   "{\"version\":1.0,\"publisher\":\"dev.owornate.hide\",\"state\":\"shown\"}",
   "{\"version\"=1;\"publisher\"=\"dev.owornate.hide\";\"state\"=\"shown\"}",
   prefix+"/*comment*/\"state\":\"shown\"}",
   prefix+"\"state\":\"shown\",}",
   prefix+"\"state\":\"shown\",\"extra\":[1,]}",
   prefix+"\"state\":\"shown\",\"extra\":[,1]}",
   prefix+"\"state\":\"shown\",\"extra\":\"bad\\x20escape\"}",
   prefix+"\"state\":\"shown\",\"extra\":NaN}",
   "\u0000"+prefix+"\"state\":\"shown\"}",
   "\u000b"+prefix+"\"state\":\"shown\"}",
   "\u00a0"+prefix+"\"state\":\"shown\"}"
  };
  for(int i=0;i<invalid.length;i++)eq(PublicHideState.parse(invalid[i]),PublicHideState.State.UNKNOWN,"strict wire rejection "+i);
 }
 private static void validStates(){
  eq(PublicHideState.parse("{\"version\":1,\"publisher\":\"dev.owornate.hide\",\"state\":\"hidden\"}"),PublicHideState.State.HIDDEN,"valid hidden");
  eq(PublicHideState.parse("{\"version\":1,\"publisher\":\"dev.owornate.hide\",\"state\":\"shown\"}"),PublicHideState.State.SHOWN,"valid shown");
  eq(PublicHideState.parse("{\"version\":1,\"publisher\":\"dev.owornate.hide\",\"state\":\"unavailable\"}"),PublicHideState.State.UNAVAILABLE,"valid unavailable");
  eq(PublicHideState.parse(" { \"state\" : \"hidden\" , \"publisher\" : \"dev.owornate.hide\" , \"version\" : 1 } \n"),PublicHideState.State.HIDDEN,"field order and whitespace accepted");
  eq(PublicHideState.parse("{\"version\":1,\"publisher\":\"dev.owornate.hide\",\"state\":\"hidden\",\"extra\":7}"),PublicHideState.State.HIDDEN,"unknown extra field ignored");
  eq(PublicHideState.parse("{\"version\":1,\"publisher\":\"dev.owornate.hide\",\"state\":\"shown\"}"),PublicHideState.State.SHOWN,"repeated shown remains shown");
 }
 private static void malformedAndWrongIdentity(){
  eq(PublicHideState.parse(null),PublicHideState.State.UNKNOWN,"null input unknown");
  eq(PublicHideState.parse(""),PublicHideState.State.UNKNOWN,"empty input unknown");
  eq(PublicHideState.parse("null"),PublicHideState.State.UNKNOWN,"settings null token unknown");
  eq(PublicHideState.parse("not json"),PublicHideState.State.UNKNOWN,"plain malformed unknown");
  eq(PublicHideState.parse("{"),PublicHideState.State.UNKNOWN,"truncated object unknown");
  eq(PublicHideState.parse("{\"publisher\":\"dev.owornate.hide\",\"state\":\"shown\"}"),PublicHideState.State.UNKNOWN,"missing version unknown");
  eq(PublicHideState.parse("{\"version\":1,\"state\":\"shown\"}"),PublicHideState.State.UNKNOWN,"missing publisher unknown");
  eq(PublicHideState.parse("{\"version\":1,\"publisher\":\"dev.owornate.hide\"}"),PublicHideState.State.UNKNOWN,"missing state unknown");
  eq(PublicHideState.parse("{\"version\":2,\"publisher\":\"dev.owornate.hide\",\"state\":\"shown\"}"),PublicHideState.State.UNKNOWN,"wrong version unknown");
  eq(PublicHideState.parse("{\"version\":\"1\",\"publisher\":\"dev.owornate.hide\",\"state\":\"shown\"}"),PublicHideState.State.UNKNOWN,"string version unknown");
  eq(PublicHideState.parse("{\"version\":1,\"publisher\":\"other\",\"state\":\"shown\"}"),PublicHideState.State.UNKNOWN,"wrong publisher unknown");
  eq(PublicHideState.parse("{\"version\":1,\"publisher\":\"dev.owornate.hide\",\"state\":\"SHOWN\"}"),PublicHideState.State.UNKNOWN,"state is case sensitive");
  eq(PublicHideState.parse("{\"version\":1,\"publisher\":\"dev.owornate.hide\",\"state\":\"enabled\"}"),PublicHideState.State.UNKNOWN,"unknown state token");
  eq(PublicHideState.parse("{\"version\":1,\"publisher\":\"dev.owornate.hide\",\"state\":true}"),PublicHideState.State.UNKNOWN,"boolean state malformed");
  eq(PublicHideState.parse("{\"version\":1,\"publisher\":\"dev.owornate.hide\",\"state\":\"shown\"} trailing"),PublicHideState.State.UNKNOWN,"trailing data unknown");
  eq(PublicHideState.parse("{\"version\":1,\"version\":1,\"publisher\":\"dev.owornate.hide\",\"state\":\"shown\"}"),PublicHideState.State.UNKNOWN,"org.json duplicate-key rejection is unknown");
  eq(PublicHideState.parse("{\"version\":1,\"publisher\":\"dev.owornate.hide\",\"state\":\"sho\\nwn\"}"),PublicHideState.State.UNKNOWN,"escaped text not accepted");
  eq(PublicHideState.parse("[\"shown\"]"),PublicHideState.State.UNKNOWN,"array unknown");
  eq(PublicHideState.parse("{\"version\":1.0,\"publisher\":\"dev.owornate.hide\",\"state\":\"shown\"}"),PublicHideState.State.UNKNOWN,"fractional version unknown");
 }
}
