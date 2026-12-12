package dev.codex.watchtheme;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.view.View;
import android.view.ViewParent;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.Map;
import java.util.WeakHashMap;
import org.json.JSONObject;

/** AP control-panel geometry. Corner masks share the panel's opaque black background. */
final class ControlCorners {
  // The 402x476 compositor mask is measured separately; this is its nominal circular fit.
  static final int SCREEN_WIDTH=402,SCREEN_HEIGHT=476,OUTER_RADIUS=73,INSET=31,MINIMUM=32;
  private final Map<View,Grid> grids=new WeakHashMap<>();
  private boolean enabled=true;
  int builds;

  void setEnabled(boolean value){enabled=value;}
  boolean isEnabled(){return enabled;}

  Tile bind(View view)throws Exception {
    ViewParent rawParent=view.getParent();
    if(!(rawParent instanceof View))throw new IllegalArgumentException("Unexpected tile parent "+rawParent);
    View parent=(View)rawParent;
    String cls=parent.getClass().getName();
    if(!cls.equals("e.e.c.b.u.h.H")&&!cls.equals("e.e.c.b.u.h.J")&&!cls.equals("m5.j")&&!cls.equals("m5.l"))throw new IllegalArgumentException("Unexpected tile parent "+cls);
    Grid grid=grids.get(parent);if(grid==null){grid=new Grid(parent);grids.put(parent,grid);}
    return new Tile(view,grid);
  }

  private static final class Grid {
    final WeakReference<View> view;
    Grid(View v){view=new WeakReference<>(v);}
  }

  final class Tile {
    final WeakReference<View> view;
    final Grid grid;
    final Drawable originalForeground;
    final boolean originalClip;
    final boolean originalOverlap;
    final Mask mask=new Mask();
    final Drawable foreground;
    boolean applied,geometryValid;
    int x,y,width,height,pagerLeft,pagerTop,pagerWidth,parentWidth;
    float[] radii=new float[4],verticalRadii=new float[4];
    Tile(View v,Grid grid){view=new WeakReference<>(v);this.grid=grid;originalForeground=v.getForeground();originalClip=v.getClipToOutline();originalOverlap=v.getHasOverlappingRendering();foreground=originalForeground==null?mask:new LayerDrawable(new Drawable[]{originalForeground,mask});}
    boolean apply()throws Exception {
      View v=view.get();if(v==null)return false;boolean changed=false;
      if(!enabled){if(applied){v.setForeground(originalForeground);v.setClipToOutline(originalClip);v.forceHasOverlappingRendering(originalOverlap);applied=false;changed=true;}return changed;}
      View parent=grid.view.get();if(parent==null||v.getWidth()==0||v.getHeight()==0)return false;
      // Coordinates are relative to the panel: add pager offset, not parent.getLeft() (page 2 J shifts by page width).
      View pager=(parent.getParent() instanceof View)?(View)parent.getParent():null;
      int nextPagerLeft=pager!=null?pager.getLeft():0;
      int nextPagerTop=pager!=null?pager.getTop():0;
      int nextPagerWidth=pager!=null?pager.getWidth():0;
      int nextParentWidth=parent.getWidth();
      int nextX=nextPagerLeft+v.getLeft();
      int nextY=nextPagerTop+parent.getTop()+v.getTop();
      int nextWidth=v.getWidth();
      int nextHeight=v.getHeight();
      if(!geometryValid||nextX!=x||nextY!=y||nextWidth!=width||nextHeight!=height
          ||nextPagerLeft!=pagerLeft||nextPagerTop!=pagerTop
          ||nextPagerWidth!=pagerWidth||nextParentWidth!=parentWidth){
        x=nextX;y=nextY;width=nextWidth;height=nextHeight;
        pagerLeft=nextPagerLeft;pagerTop=nextPagerTop;pagerWidth=nextPagerWidth;parentWidth=nextParentWidth;
        geometryValid=true;
        int screenW=SCREEN_WIDTH,screenH=SCREEN_HEIGHT;
        try{int dw=v.getResources().getDisplayMetrics().widthPixels,dh=v.getResources().getDisplayMetrics().heightPixels;if(dw>0&&dh>0){screenW=dw;screenH=dh;}}catch(Exception ignored){}
        float[] axes=CornerGeometry.axes(screenW,screenH,x,y,width,height,OUTER_RADIUS,MINIMUM);
        float[] next=Arrays.copyOfRange(axes,0,4),nextVertical=Arrays.copyOfRange(axes,4,8);
        if(!Arrays.equals(next,radii)||!Arrays.equals(nextVertical,verticalRadii)){radii=next;verticalRadii=nextVertical;mask.radii=next;mask.verticalRadii=nextVertical;mask.rebuild();v.invalidate();changed=true;}
      }
      if(!applied||v.getForeground()!=foreground){v.setClipToOutline(false);v.setForeground(foreground);v.forceHasOverlappingRendering(true);applied=true;changed=true;}
      return changed;
    }
    JSONObject describe()throws Exception {
      JSONObject result=new JSONObject();result.put("enabled",applied).put("x",x).put("y",y).put("width",width).put("height",height)
          .put("pagerLeft",pagerLeft).put("pagerTop",pagerTop).put("pagerWidth",pagerWidth).put("parentWidth",parentWidth)
          .put("tl",radii[0]).put("tr",radii[1]).put("br",radii[2]).put("bl",radii[3])
          .put("tlY",verticalRadii[0]).put("trY",verticalRadii[1]).put("brY",verticalRadii[2]).put("blY",verticalRadii[3]);return result;
    }
  }

  private final class Mask extends Drawable {
    final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    final Path corners=new Path();
    float[] radii=new float[4],verticalRadii=new float[4];
    Mask(){paint.setColor(0xff000000);}
    protected void onBoundsChange(Rect bounds){rebuild();}
    void rebuild(){
      Rect bounds=getBounds();corners.reset();if(bounds.isEmpty())return;
      for(int corner=0;corner<4;corner++){
        double radius=radii[corner],vertical=verticalRadii[corner];if(radius<=0||vertical<=0)continue;
        float ox=(corner==1||corner==2)?bounds.right:bounds.left;
        float oy=corner>=2?bounds.bottom:bounds.top;
        float sx=(corner==1||corner==2)?-1:1,sy=corner>=2?-1:1;
        corners.moveTo(ox,oy);corners.lineTo(ox,oy+sy*(float)vertical);
        for(int step=1;step<=32;step++){double[] point=CornerGeometry.point(radius,step/32.0);corners.lineTo(ox+sx*(float)point[0],oy+sy*(float)(point[1]*vertical/radius));}
        corners.close();
      }
      builds++;invalidateSelf();
    }
    public void draw(Canvas canvas){canvas.drawPath(corners,paint);}
    public void setAlpha(int alpha){paint.setAlpha(alpha);invalidateSelf();}
    public void setColorFilter(ColorFilter ignored){}
    public int getOpacity(){return PixelFormat.TRANSLUCENT;}
  }
}
