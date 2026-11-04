"""Exercise opt-in demo ownership with an in-memory store, not Android SQLite."""
from pathlib import Path
import subprocess
root=Path(__file__).resolve().parents[1]
out=root/'.tools/demo-tests'
src=out/'src'
files={
'android/content/SharedPreferences.java': '''package android.content;
import java.util.Set;
public interface SharedPreferences {
 Set<String> getStringSet(String key, Set<String> fallback);
 Editor edit();
 interface Editor { Editor putStringSet(String key, Set<String> value); boolean commit(); }
}''',
'android/content/Context.java': '''package android.content;
import java.util.*;
public class Context {
 public static final int MODE_PRIVATE=0;
 private final Map<String,SharedPreferences> all=new HashMap<>();
 public SharedPreferences getSharedPreferences(String name,int mode) {return all.computeIfAbsent(name,n->new Prefs());}
 private static class Prefs implements SharedPreferences {
  final Map<String,Set<String>> values=new HashMap<>();
  public Set<String> getStringSet(String key,Set<String> fallback){return values.getOrDefault(key,fallback);}
  public Editor edit(){return new Editor(){
   final Map<String,Set<String>> pending=new HashMap<>();
   public Editor putStringSet(String key,Set<String> value){pending.put(key,new HashSet<>(value));return this;}
   public boolean commit(){values.putAll(pending);return true;}
  };}
 }
}''',
'com/quietreader/app/BookStore.java': '''package com.quietreader.app;
import java.util.*;
class BookStore {
 final Map<Long,Book> books=new HashMap<>();
 final Map<Long,ShelfGroup> groups=new HashMap<>();
 final Set<Long> failedRemovals=new HashSet<>();
 long nextBook=1,nextGroup=1;
 long createGroup(String name){for(ShelfGroup g:groups.values())if(g.name.equals(name))return -1;
  long id=nextGroup++;groups.put(id,new ShelfGroup(id,name,groups.size()));return id;}
 Book add(String name,byte[] data){TxtBook text=TxtBook.parse(data,name);if(text.text.isEmpty())throw new AssertionError("empty demo");
  Book b=new Book(nextBook++,text.title,text.author,text.readableChars,0,0);books.put(b.id,b);return b;}
 boolean moveToGroup(long id,long group){Book b=books.get(id);if(b==null)return false;
  books.put(id,new Book(b.id,b.title,b.author,b.chars,0,0,group,0,0,0));return true;}
 void remove(long id){if(!failedRemovals.contains(id))books.remove(id);}
 boolean deleteGroup(long id){if(groups.remove(id)==null)return false;
  for(Book b:new ArrayList<>(books.values()))if(b.groupId==id)moveToGroup(b.id,0);return true;}
 List<Book> list(){return new ArrayList<>(books.values());}
 List<ShelfGroup> listGroups(){return new ArrayList<>(groups.values());}
}''',
'com/quietreader/app/DemoShelvesTest.java': '''package com.quietreader.app;
import android.content.Context;
import java.nio.charset.StandardCharsets;
public class DemoShelvesTest {
 static int checks;
 static void check(boolean value,String message){checks++;if(!value)throw new AssertionError(message);}
 public static void main(String[] args){
  Context context=new Context(); BookStore store=new BookStore();
  long realGroup=store.createGroup("我的书");
  Book real=store.add("真实用户书.txt","书名：真实用户书\\n作者：用户\\n\\n第一章 出发\\n这是用户保留的正文。".getBytes(StandardCharsets.UTF_8));
  store.moveToGroup(real.id,realGroup);
  check(DemoShelves.add(context,store)==60,"five groups with twelve books");
  check(store.list().size()==61,"real book retained during add");
  check(store.listGroups().size()==6,"real group retained during add");
  check(DemoShelves.add(context,store)==0,"repeated add is idempotent");
  long demoGroup=store.listGroups().stream().filter(g->g.id!=realGroup).findFirst().get().id;
  store.moveToGroup(real.id,demoGroup);
  long demoBook=store.list().stream().filter(b->b.id!=real.id).findFirst().get().id;
  store.moveToGroup(demoBook,realGroup);
  store.failedRemovals.add(demoBook);
  check(!DemoShelves.clear(context,store),"failed removal remains owned for retry");
  check(store.books.containsKey(real.id),"real book in demo group is never deleted");
  check(store.books.get(real.id).groupId==0,"real book returns to ungrouped");
  check(store.groups.containsKey(realGroup),"user group is never deleted");
  store.failedRemovals.clear();
  check(DemoShelves.clear(context,store),"retry removes remaining demo book");
  check(store.list().size()==1,"moved demo book removed by identity");
  check(DemoShelves.clear(context,store),"clear is idempotent");
  store.createGroup("演示·山野");
  check(DemoShelves.add(context,store)==48,"conflicting user group is not claimed");
  check(DemoShelves.clear(context,store),"clear second batch");
  check(store.listGroups().size()==2,"conflicting real group survives clear");
  check(store.list().size()==1,"real book survives all clears");
  System.out.println("DemoShelvesTest: "+checks+" checks passed (in-memory store; not SQLite)");
 }
}'''
}
for name,content in files.items():
 p=src/name;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(content,encoding='utf-8')
app=root/'app/src/main/java/com/quietreader/app'
java=root/'.tools/jdk/bin'
sources=[str(p) for p in src.rglob('*.java')]+[str(app/name) for name in ['DemoShelves.java','Book.java','ShelfGroup.java','TxtBook.java']]
subprocess.run([str(java/'javac.exe'),'-encoding','UTF-8','-d',str(out/'classes'),*sources],check=True)
subprocess.run([str(java/'java.exe'),'-Dfile.encoding=UTF-8','-cp',str(out/'classes'),'com.quietreader.app.DemoShelvesTest'],check=True)
