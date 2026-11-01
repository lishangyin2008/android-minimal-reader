import com.quietreader.app.OpenBookGesture;

public final class OpenBookGestureTest {
    static int checks;
    static void check(boolean ok,String message){checks++;if(!ok)throw new AssertionError(message);}
    public static void main(String[] args){
        OpenBookGesture g=new OpenBookGesture(8);
        g.begin(200,200,200);g.move(100,201);check(g.release(0),"long left drag opens");check(!g.release(-900),"release is consumed");
        g.begin(200,200,200);g.move(180,202);check(!g.release(0),"short drag springs back");
        g.begin(200,200,200);g.move(170,202);check(g.release(-900),"quick left flick opens");
        g.begin(200,200,200);g.move(199,250);g.move(60,260);check(g.isVertical(),"vertical direction stays locked");check(!g.release(-900),"vertical must not open");
        g.begin(200,200,200);g.move(220,200);check(g.getProgress()==0,"right drag is clamped");check(!g.release(900),"right drag stays home");
        g.begin(200,200,200);g.move(80,200);check(!g.release(900),"strong reverse motion cancels");
        g.begin(200,200,200);g.move(50,200);g.cancel();check(!g.release(-1000),"cancel cannot open");
        g.begin(200,200,200);g.move(180,180);check(!g.isHorizontal()&&!g.isVertical(),"ambiguous diagonal waits");check(!g.release(-900),"ambiguous diagonal does not open");
        g.begin(100,200,200,.6f);g.move(150,200);check(g.getProgress()<.3f,"regrabbing can reverse progress");check(!g.release(0),"reverse settles closed");
        g.begin(200,200,200);g.move(1000,200);check(g.getProgress()==0,"lower bound");
        g.begin(200,200,200);g.move(-1000,200);check(g.getProgress()==1,"upper bound");
        System.out.println("PASS: "+checks+" gesture checks");
    }
}
