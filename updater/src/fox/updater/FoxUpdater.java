package fox.updater;

import java.nio.file.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.client.screen.v1.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.FriendsButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.toasts.AdvancementToast;
import net.minecraft.network.chat.Component;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.util.Util;

/** Main menu only. No connections to game servers and no hooks into a running world. */
public final class FoxUpdater implements ClientModInitializer {
    enum State { IDLE, CHECKING, AVAILABLE, DOWNLOADING, READY, CURRENT, FAILED, CONFLICT, APPLIED }
    private State state=State.IDLE;
    private boolean open,consumed;
    private long shownAt=-1;
    private Updates.Offer offer;
    private String detail="";
    private static final int WIDTH=162, TOP=7, RIGHT=8;
    private static final int CREAM=0xffffedd1,GOLD=0xffffbd63;
    private static Path origin(String id){
        return FabricLoader.getInstance().getModContainer(id)
                .map(m->m.getOrigin().getPaths().getFirst().toAbsolutePath().normalize()).orElse(null);
    }
    @Override public void onInitializeClient(){
        ScreenEvents.AFTER_INIT.register((mc,screen,w,h)->{
            if(!(screen instanceof TitleScreen menu))return;
            if(state==State.IDLE)check(mc,false);
            var button=new UpdateButton(mc);
            Screens.getWidgets(screen).add(button);
            // Wait until all the other mods have added their menu shortcuts.
            ScreenEvents.beforeExtract(screen).register((s,g)->button.arrange(menu));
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
    private void notice(State next,String text,boolean show){
        state=next;
        detail=text;
        open=show;
        shownAt=-1;
    }
    private boolean visible(Minecraft mc){
        if(!open||mc.gui.overlay()!=null)return false;
        if(state==State.AVAILABLE)return true;
        // A completed check can arrive while the loading screen still covers the menu.
        long now=Util.getMillis();
        if(shownAt<0)shownAt=now;
        if(now-shownAt>=AdvancementToast.DISPLAY_TIME*mc.gui.toastManager().getNotificationDisplayTimeMultiplier())
            open=false;
        return open;
    }
    private void fail(Exception ex,boolean show){
        System.err.println("[FOX Updater] "+ex.getClass().getSimpleName()+": "+
            (ex instanceof Installer.Conflict?"local file differs":"release check or installation failed"));
        if(ex instanceof Installer.Conflict){
            notice(State.CONFLICT,ex.getMessage(),true);
        }else notice(State.FAILED,"Проверь подключение к GitHub",show);
    }
    private void check(Minecraft mc,boolean manual){
        if(busy()||state==State.READY){notice(state,detail,true);return;}
        notice(State.CHECKING,"",manual);
        Thread.ofPlatform().daemon().name("FOX update check").start(()->{
            try{
                Path root=mc.gameDirectory.toPath().toRealPath();
                Path home=Installer.checked(root,Installer.DIR);
                Path status=Installer.checked(home,"status");
                String receipt=Files.isRegularFile(status)?Files.readString(status).strip():"";
                if(Files.exists(Installer.checked(home,"incomplete"))){
                    mc.execute(()->notice(State.CONFLICT,"Проверь .fox-updater/backups",true));return;
                }
                var found=Updates.check(root,origin("foxupdater"),origin("foxpoe"));
                if("done".equals(receipt))Files.deleteIfExists(status);
                mc.execute(()->{
                    offer=found;
                    if(found!=null){
                        boolean retry=receipt.equals("error")||receipt.equals("pending");
                        notice(State.AVAILABLE,retry?"Не установлено. Повторить?":found.title(),true);
                    }else if(receipt.equals("done")){
                        notice(State.APPLIED,"Обновление установлено",true);
                    }else{
                        notice(State.CURRENT,"У тебя последняя версия",manual);
                    }
                });
            }catch(Exception e){mc.execute(()->fail(e,manual));}
        });
    }
    private void download(Minecraft mc){
        var selected=offer;
        notice(State.DOWNLOADING,"",true);
        Thread.ofPlatform().daemon().name("FOX update download").start(()->{
            try{
                Updates.prepare(mc.gameDirectory.toPath().toRealPath(),origin("foxupdater"),selected);
                mc.execute(()->notice(State.READY,"Запусти игру ещё раз",true));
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
        if(!visible(mc))return false;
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
    private static final String[] FACE={
        "###        ###","#oo#      #oo#","#oco######oco#","#ocoohhhhooco#",
        "#oooooooooooo#","#oo#oooooo#oo#","#co#oooooo#oc#","#ccooohhooocc#",
        " #ccc####ccc# ","  #ccc##ccc#  ","   ##cccc##   ","     ####     "
    };
    private static final String[] BADGE={"  ###  "," #hyy# ","#yy#yy#","#yy#yy#","#yyyyy#","#yy#yy#"," #yyy# ","  ###  "};
    private static void icon(GuiGraphicsExtractor g,String[] rows,int left,int top,int alpha){
        for(int y=0;y<rows.length;y++)for(int x=0;x<rows[y].length();x++){
            int color=switch(rows[y].charAt(x)){
                case '#'->0x392012; case 'o'->0xf48125; case 'c'->0xfff0ce;
                case 'h'->0xffbf60; case 'y'->0xffdc33; default->0;
            };
            if(color!=0)g.fill(left+x,top+y,left+x+1,top+y+1,alpha|color);
        }
    }
    private final class UpdateButton extends Button {
        private boolean arranged;
        private State hint;
        UpdateButton(Minecraft mc){
            super(0,0,20,20,Component.literal("FOX Updater"),b->check(mc,true),DEFAULT_NARRATION);
        }
        void arrange(TitleScreen screen){
            if(!arranged){
                var widgets=Screens.getWidgets(screen);
                int y=widgets.stream().filter(FriendsButton.class::isInstance)
                    .mapToInt(AbstractWidget::getY).findFirst().orElse(screen.height/4+120);
                var row=widgets.stream().filter(b->b!=this && b.isVisible() && b.getY()==y
                    && b.getWidth()==20 && b.getHeight()==20 && Math.abs(b.getX()+10-screen.width/2)<=100)
                    .sorted(java.util.Comparator.comparingInt(AbstractWidget::getX)).toList();
                int x=screen.width/2-10-row.size()*12;
                for(var b:row){b.setX(x);x+=24;}
                setPosition(x,y);
                arranged=true;
            }
            if(hint!=state){
                hint=state;
                setTooltip(Tooltip.create(Component.literal(switch(state){
                    case AVAILABLE->"Доступно обновление";
                    case READY->"Обновление готово";
                    case DOWNLOADING->"Скачиваю файлы…";
                    default->"Проверить обновления";
                })));
            }
        }
        @Override protected void extractContents(GuiGraphicsExtractor g){
            extractDefaultSprite(g);
            int a=Math.round(255*getAlpha())<<24;
            if(a==0)return;
            icon(g,FACE,getX()+3,getY()+4,a);
            if(state==State.AVAILABLE||state==State.DOWNLOADING||state==State.READY)
                icon(g,BADGE,getX()+13,getY()+11,a);
        }
    }
    private void draw(Minecraft c,GuiGraphicsExtractor g,int w){
        if(!visible(c))return;
        int mx=g.mouseX(),my=g.mouseY(),l=w-WIDTH-RIGHT;
        g.nextStratum();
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
