package android.content; import java.util.*; public class IntentFilter { final Set<String> l=new HashSet<>(); public IntentFilter(String a){l.add(a);} public void addAction(String a){l.add(a);} }
