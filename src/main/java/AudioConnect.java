import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

/** Small dependency-free local server for Audio Connect. */
public class AudioConnect {
  static final int PORT=8080;
  static final Map<String,String> users=new ConcurrentHashMap<>(); // username -> PBKDF2 digest
  static final Map<String,String> sessions=new ConcurrentHashMap<>(); // token -> username
  static final Map<String,Room> rooms=new ConcurrentHashMap<>();
  static final Map<String,Signal> signals=new ConcurrentHashMap<>();
  static final Map<String,Waiter> waiting=new ConcurrentHashMap<>();
  static final Map<String,Long> lastPoll=new ConcurrentHashMap<>();
  static final Set<String> INTERESTS=Set.of("Technology & Coding","Movies & Web Series","Sports","Music","Books & Learning","Travel & Food","Anyone / Random");
  record Waiter(String user,String interest,boolean group,long since){}
  static class Room { String id,interest; final LinkedHashSet<String> members=new LinkedHashSet<>(); final Map<String,String> status=new ConcurrentHashMap<>(); long created=System.currentTimeMillis(); Room(String i,String x){id=i;interest=x;} synchronized void add(String u){members.add(u);status.put(u,"In Talk");} }
  static class Signal { final Queue<Map<String,Object>> q=new ConcurrentLinkedQueue<>(); }
  public static void main(String[] args)throws Exception{
    HttpServer server=HttpServer.create(new InetSocketAddress(PORT),0);
    server.createContext("/api/",AudioConnect::api); server.createContext("/",AudioConnect::staticFile);
    server.setExecutor(Executors.newCachedThreadPool()); server.start();
    System.out.println("Audio Connect running at http://localhost:"+PORT);
  }
  static void api(HttpExchange x)throws IOException {
    cors(x); if(x.getRequestMethod().equals("OPTIONS")){x.sendResponseHeaders(204,-1);return;}
    try {String path=x.getRequestURI().getPath(), method=x.getRequestMethod(); Map<String,Object>b=body(x); String token=x.getRequestHeaders().getFirst("Authorization"); if(token!=null)token=token.replace("Bearer ",""); String me=token==null?null:sessions.get(token);
      if(path.equals("/api/register")&&method.equals("POST")){String u=str(b,"username").trim().toLowerCase(),p=str(b,"password"); if(u.length()<3||p.length()<6)throw new HttpErr(400,"Use a username of 3+ characters and password of 6+."); if(users.putIfAbsent(u,hash(p))!=null)throw new HttpErr(409,"That username is already taken."); json(x,200,Map.of("token",session(u),"username",u));return;}
      if(path.equals("/api/login")&&method.equals("POST")){String u=str(b,"username").trim().toLowerCase(),p=str(b,"password");String h=users.get(u);if(h==null||!verify(p,h))throw new HttpErr(401,"Username or password is incorrect.");json(x,200,Map.of("token",session(u),"username",u));return;}
      if(me==null)throw new HttpErr(401,"Please log in first.");
      if(path.equals("/api/start")&&method.equals("POST")){String interest=str(b,"interest");boolean group=Boolean.TRUE.equals(b.get("group"));if(!INTERESTS.contains(interest))throw new HttpErr(400,"Choose an available interest."); leave(me);Room r=findRoom(me,interest,group);if(r==null)waiting.put(me,new Waiter(me,interest,group,System.currentTimeMillis()));json(x,200,Map.of("ok",true));return;}
      if(path.equals("/api/leave")){leave(me);json(x,200,Map.of("ok",true));return;}
      if(path.equals("/api/poll")){lastPoll.put(me,System.currentTimeMillis());Room r=roomOf(me);List<Map<String,String>> peers=new ArrayList<>();String room="",interest="",status="Waiting";if(r!=null){room=r.id;interest=r.interest;status=r.status.getOrDefault(me,"In Talk");synchronized(r){for(String p:r.members)if(!p.equals(me))peers.add(Map.of("id",p,"status",r.status.getOrDefault(p,"In Talk")));}} Signal s=signals.computeIfAbsent(me,k->new Signal());List<Map<String,Object>> msgs=new ArrayList<>();Map<String,Object> m;while((m=s.q.poll())!=null)msgs.add(m);json(x,200,Map.of("status",status,"room",room,"interest",interest,"peers",peers,"signals",msgs));return;}
      if(path.equals("/api/signal")&&method.equals("POST")){String to=str(b,"to");if(!isPeer(me,to))throw new HttpErr(403,"That person is not in your call.");Map<String,Object> m=new HashMap<>();m.put("from",me);m.put("kind",str(b,"kind"));m.put("data",b.get("data"));signals.computeIfAbsent(to,k->new Signal()).q.add(m);json(x,200,Map.of("ok",true));return;}
      if(path.equals("/api/interests")){List<Map<String,Object>> out=new ArrayList<>();for(String i:INTERESTS){long waitingCount=waiting.values().stream().filter(w->w.interest.equals(i)).count();long talking=rooms.values().stream().filter(r->r.interest.equals(i)).mapToLong(r->r.members.size()).sum();out.add(Map.of("name",i,"waiting",waitingCount,"talking",talking));}json(x,200,out);return;}
      throw new HttpErr(404,"Not found.");
    }catch(HttpErr e){json(x,e.code,Map.of("error",e.getMessage()));}catch(Exception e){e.printStackTrace();json(x,500,Map.of("error","Server error."));}
  }
  static synchronized Room findRoom(String u,String interest,boolean group){long now=System.currentTimeMillis(); waiting.entrySet().removeIf(e->now-e.getValue().since>120000);
    if(group){for(Room r:rooms.values())if(r.interest.equals(interest)&&r.members.size()<3&&now-r.created<30000){r.add(u);return r;}}
    for(Waiter w:waiting.values())if(!w.user.equals(u)&&w.interest.equals(interest)&&(!group&&!w.group||group&&w.group)){if(waiting.remove(w.user,w)){Room r=new Room(UUID.randomUUID().toString(),interest);r.add(w.user);r.add(u);rooms.put(r.id,r);return r;}}
    return null;
  }
  static synchronized void leave(String u){waiting.remove(u);Room r=roomOf(u);if(r!=null){synchronized(r){r.members.remove(u);r.status.remove(u);if(r.members.isEmpty())rooms.remove(r.id);}}signals.remove(u);}
  static Room roomOf(String u){for(Room r:rooms.values())if(r.members.contains(u))return r;return null;}
  static boolean isPeer(String a,String b){Room r=roomOf(a);return r!=null&&r.members.contains(b);}
  static String session(String u){String t=UUID.randomUUID().toString();sessions.put(t,u);return t;}
  static String hash(String p)throws Exception{byte[] salt=new byte[16];new SecureRandom().nextBytes(salt);byte[] out=derive(p,salt);return Base64.getEncoder().encodeToString(salt)+":"+Base64.getEncoder().encodeToString(out);}
  static boolean verify(String p,String h)throws Exception{String[] a=h.split(":");return MessageDigest.isEqual(derive(p,Base64.getDecoder().decode(a[0])),Base64.getDecoder().decode(a[1]));}
  static byte[] derive(String p,byte[] salt)throws Exception{var spec=new javax.crypto.spec.PBEKeySpec(p.toCharArray(),salt,120000,256);return javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();}
  static class HttpErr extends RuntimeException{int code;HttpErr(int c,String m){super(m);code=c;}}
  @SuppressWarnings("unchecked") static Map<String,Object> body(HttpExchange x)throws Exception{String s=new String(x.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);return s.isBlank()?new HashMap<>(): (Map<String,Object>)new Parser(s).value();}
  static String str(Map<String,Object> m,String k){Object v=m.get(k);return v==null?"":v.toString();}
  static void cors(HttpExchange x){x.getResponseHeaders().set("Access-Control-Allow-Origin","*");x.getResponseHeaders().set("Access-Control-Allow-Headers","Authorization, Content-Type");x.getResponseHeaders().set("Access-Control-Allow-Methods","GET, POST, OPTIONS");}
  static void json(HttpExchange x,int code,Object o)throws IOException{byte[] a=stringify(o).getBytes(StandardCharsets.UTF_8);x.getResponseHeaders().set("Content-Type","application/json; charset=utf-8");x.sendResponseHeaders(code,a.length);x.getResponseBody().write(a);x.close();}
  static void staticFile(HttpExchange x)throws IOException{String p=x.getRequestURI().getPath();if(p.equals("/"))p="/index.html";Path f=Path.of("src/main/resources/static"+p).normalize();if(!f.startsWith(Path.of("src/main/resources/static"))||!Files.isRegularFile(f)){x.sendResponseHeaders(404,-1);return;}byte[] a=Files.readAllBytes(f);x.getResponseHeaders().set("Content-Type",p.endsWith(".html")?"text/html; charset=utf-8":"text/plain");x.sendResponseHeaders(200,a.length);x.getResponseBody().write(a);x.close();}
  static String stringify(Object o){if(o==null)return"null";if(o instanceof String s)return"\""+s.replace("\\","\\\\").replace("\"","\\\"").replace("\n","\\n").replace("\r","\\r")+"\"";if(o instanceof Number||o instanceof Boolean)return o.toString();if(o instanceof Map<?,?>m){List<String>a=new ArrayList<>();m.forEach((k,v)->a.add(stringify(k.toString())+":"+stringify(v)));return"{"+String.join(",",a)+"}";}if(o instanceof Collection<?>c){List<String>a=new ArrayList<>();c.forEach(v->a.add(stringify(v)));return"["+String.join(",",a)+"]";}return stringify(o.toString());}
  static class Parser{String s;int i;Parser(String s){this.s=s;}Object value(){ws();char c=s.charAt(i);if(c=='{'){i++;Map<String,Object>m=new LinkedHashMap<>();ws();while(s.charAt(i)!='}'){String k=(String)value();ws();i++;Object v=value();m.put(k,v);ws();if(s.charAt(i)==','){i++;ws();}else break;}i++;return m;}if(c=='['){i++;List<Object>a=new ArrayList<>();ws();while(s.charAt(i)!=']'){a.add(value());ws();if(s.charAt(i)==','){i++;ws();}else break;}i++;return a;}if(c=='"'){i++;StringBuilder b=new StringBuilder();while(i<s.length()&&s.charAt(i)!='"'){char z=s.charAt(i++);if(z=='\\'&&i<s.length()){char e=s.charAt(i++);b.append(e=='n'?'\n':e=='r'?'\r':e);}else b.append(z);}i++;return b.toString();}int st=i;while(i<s.length()&&",}:] \r\n".indexOf(s.charAt(i))<0)i++;String v=s.substring(st,i);return v.equals("true")?true:v.equals("false")?false:v.equals("null")?null:v; }void ws(){while(i<s.length()&&Character.isWhitespace(s.charAt(i)))i++;}}
}
