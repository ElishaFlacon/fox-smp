package fox.updater;

import java.nio.file.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.client.screen.v1.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.TitleScreen;

/** Main menu only. No connections to game servers and no hooks into a running world. */
public final class FoxUpdater implements ClientModInitializer {
    enum State { IDLE, CHECKING, AVAILABLE, DOWNLOADING, READY, CURRENT, FAILED, CONFLICT, APPLIED }
    private State state=State.IDLE;
    private boolean open,consumed;
    private Updates.Offer offer;
    private String detail="";
    private static final int WIDTH=162, TOP=7, RIGHT=8;
    private static final int CREAM=0xffffedd1,GOLD=0xffffbd63,BROWN=0xff291911;
    private static Path origin(String id){
        return FabricLoader.getInstance().getModContainer(id)
                .map(m->m.getOrigin().getPaths().getFirst().toAbsolutePath().normalize()).orElse(null);
    }
    @Override public void onInitializeClient(){
        ScreenEvents.AFTER_INIT.register((mc,screen,w,h)->{
            if(!(screen instanceof TitleScreen))return;
            if(state==State.IDLE)check(mc,false);
            ScreenEvents.afterExtract(screen).register((s,g)->draw(mc,g,s.width));
            ScreenMouseEvents.allowMouseClick(screen).register((s,m)->{
                if(!m.isLeftMouse())return true;
                consumed=hit(mc,s.width,m.x(),m.y());return !consumed;
            });
            ScreenMouseEvents.allowMouseRelease(screen).register((s,m)->{
                if(m.isLeftMouse()&&consumed){consumed=false;return false;}return true;
            });
        });
    }
    private boolean busy(){return state==State.CHECKING||state==State.DOWNLOADING;}
    private void fail(Exception ex,boolean show){
        System.err.println("[FOX Updater] "+ex.getClass().getSimpleName()+": "+
            (ex instanceof Installer.Conflict?"local file differs":"release check or installation failed"));
        if(ex instanceof Installer.Conflict){
            state=State.CONFLICT;detail=ex.getMessage();open=true;
        }else{state=State.FAILED;detail="Проверь подключение к GitHub";open=show;}
    }
    private void check(Minecraft mc,boolean manual){
        if(busy()||state==State.READY){open=true;return;}
        state=State.CHECKING;open=manual;
        Thread.ofPlatform().daemon().name("FOX update check").start(()->{
            try{
                Path root=mc.gameDirectory.toPath().toRealPath();
                Path home=Installer.checked(root,Installer.DIR);
                Path status=Installer.checked(home,"status");
                String receipt=Files.isRegularFile(status)?Files.readString(status).strip():"";
                if(Files.exists(Installer.checked(home,"incomplete"))){
                    mc.execute(()->{state=State.CONFLICT;detail="Проверь .fox-updater/backups";open=true;});return;
                }
                var found=Updates.check(root,origin("foxpoe"));
                if("done".equals(receipt))Files.deleteIfExists(status);
                mc.execute(()->{
                    offer=found;
                    if(found!=null){
                        state=State.AVAILABLE;
                        detail=receipt.equals("error")||receipt.equals("pending")?"Не установлено. Повторить?":found.release().title();
                        open=true;
                    }else{
                        state=receipt.equals("done")?State.APPLIED:State.CURRENT;
                        detail=state==State.APPLIED?"Обновление установлено":"У тебя последняя версия";
                        open=manual||state==State.APPLIED;
                    }
                });
            }catch(Exception e){mc.execute(()->fail(e,manual));}
        });
    }
    private void download(Minecraft mc){
        var selected=offer;
        state=State.DOWNLOADING;
        Thread.ofPlatform().daemon().name("FOX update download").start(()->{
            try{
                Updates.prepare(mc.gameDirectory.toPath().toRealPath(),origin("foxupdater"),selected);
                mc.execute(()->{state=State.READY;detail="Запусти игру ещё раз";});
            }catch(Exception e){mc.execute(()->fail(e,true));}
        });
    }
    private String label(){
        return switch(state){
            case AVAILABLE->"Обновить";
            case FAILED,CONFLICT->"Проверить ещё раз";
            case READY->"Выйти для установки";
            default->"";
        };
    }
    private boolean hit(Minecraft mc,int width,double x,double y){
        int l=width-WIDTH-RIGHT;
        if(!open){
            if(x<width-34||x>=width-8||y<8||y>=30)return false;
            check(mc,true);return true;
        }
        var bounds=layout(mc);
        if(x<l||x>=width-RIGHT||y<TOP||y>=TOP+bounds.height())return false;
        if(x>=width-28&&y<TOP+17){open=false;return true;}
        if(!label().isEmpty()&&x>=l+7&&x<width-RIGHT-7&&y>=bounds.buttonY()&&y<bounds.buttonY()+16){
            switch(state){
                case AVAILABLE->download(mc);
                case READY->mc.stop();
                case FAILED,CONFLICT->check(mc,true);
                default->{}
            }
        }
        return true;
    }
    private record Layout(String first,String second,int buttonY,int height){}
    private Layout layout(Minecraft c){
        String msg=switch(state){
            case CHECKING->"Проверяю обновления…";
            case DOWNLOADING->"Скачиваю файлы…";
            default->detail;
        };
        int width=WIDTH-16;
        String first=c.font.plainSubstrByWidth(msg,width);
        if(first.length()<msg.length()&&first.lastIndexOf(' ')>6)first=first.substring(0,first.lastIndexOf(' '));
        String rest=msg.substring(first.length()).stripLeading();
        String second=c.font.plainSubstrByWidth(rest,width);
        if(second.length()<rest.length())second=c.font.plainSubstrByWidth(rest,width-10)+"…";
        // Nine-pixel text rows have a seven-pixel margin above the button.
        int button=TOP+22+(second.isEmpty()?0:11)+9+7;
        return new Layout(first,second,button,button-TOP+(label().isEmpty()?0:22));
    }
    private static void box(GuiGraphicsExtractor g,int x,int y,int w,int h,int fill,int edge){
        g.fill(x+1,y+2,x+w+2,y+h+2,0x64000000);
        g.fill(x,y+1,x+w,y+h-1,edge);g.fill(x+1,y,x+w-1,y+h,edge);
        g.fill(x+1,y+1,x+w-1,y+h-1,fill);
    }
    private static void fox(GuiGraphicsExtractor g,int x,int y){
        String[] pattern={"oox    xoo","oiox  xoio","oiiiooiiio","oooooooooo","ooiooooioo","coiooooioc"," ccoooocc ","  cciicc  ","   cccc   "};
        for(int i=0;i<pattern.length;i++)for(int j=0;j<pattern[i].length();j++){
            char tile=pattern[i].charAt(j);
            if(tile!=' ')g.fill(x+j,y+i,x+j+1,y+i+1,tile=='o'?0xffff9733:tile=='c'?CREAM:0xff482512);
        }
    }
    private void draw(Minecraft c,GuiGraphicsExtractor g,int w){
        int mx=g.mouseX(),my=g.mouseY(),l=w-WIDTH-RIGHT;
        g.nextStratum();
        if(!open){
            boolean hover=mx>=w-34&&mx<w-8&&my>=8&&my<30;
            box(g,w-34,8,26,22,hover?0xff533121:BROWN,hover?GOLD:0xffa66c3f);
            fox(g,w-31,15);
            int k=w-16;
            int color=state==State.FAILED?0xffff8774:state==State.AVAILABLE||state==State.READY?GOLD:CREAM;
            g.fill(k-1,14,k+1,19,color);g.fill(k-3,17,k+3,18,color);
            g.fill(k-2,18,k+2,19,color);g.fill(k-1,19,k+1,20,color);g.fill(k-3,21,k+3,22,color);
            if(hover){
                String msg=state==State.READY?"Обновление готово":"Проверить обновления";
                int len=c.font.width(msg);
                box(g,w-42-len-10,10,len+10,17,BROWN,0xff945d39);g.text(c.font,msg,w-47-len,15,CREAM);
            }
            return;
        }
        var bounds=layout(c);
        box(g,l,TOP,WIDTH,bounds.height(),0xff251710,0xffb77947);
        g.fill(l+1,TOP+1,w-RIGHT-1,TOP+17,0xff432719);g.fill(l+1,TOP+17,w-RIGHT-1,TOP+18,0xff704327);
        fox(g,l+7,TOP+5);
        String title=switch(state){
            case AVAILABLE->"FOX SMP  ·  "+offer.release().tag();
            case READY->"Файлы готовы";
            case DOWNLOADING->"Загрузка";
            case FAILED->"Сбой обновления";
            case CONFLICT->"Файл изменён";
            default->"FOX Updater";
        };
        g.text(c.font,title,l+22,TOP+5,GOLD);
        int close=mx>=w-28&&mx<w-RIGHT&&my>=TOP&&my<TOP+17?0xffff8c6b:CREAM;
        for(int i=0;i<6;i++){g.fill(w-21+i,TOP+6+i,w-20+i,TOP+7+i,close);g.fill(w-16-i,TOP+6+i,w-15-i,TOP+7+i,close);}
        g.text(c.font,bounds.first(),l+8,TOP+22,CREAM,false);
        g.text(c.font,bounds.second(),l+8,TOP+33,CREAM,false);
        if(!label().isEmpty()){
            int y=bounds.buttonY();
            boolean hover=mx>=l+7&&mx<w-RIGHT-7&&my>=y&&my<y+16;
            box(g,l+7,y,WIDTH-14,16,hover?0xff975223:0xff6a3a1c,hover?0xffffd088:0xffbc7841);
            g.centeredText(c.font,label(),l+WIDTH/2,y+4,CREAM);
        }
    }
}
