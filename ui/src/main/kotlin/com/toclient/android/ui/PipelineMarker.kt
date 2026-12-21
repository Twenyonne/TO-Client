package com.toclient.android.ui
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
class PipelineMarker(c:Context,private val palette:ToPalette,private val ready:Boolean,private val before:Boolean,private val after:Boolean):View(c){
 private val p=Paint(Paint.ANTI_ALIAS_FLAG)
 override fun onDraw(canvas:Canvas){val x=width/2f;val y=height/2f;val r=context.dp(7).toFloat()
  p.style=Paint.Style.STROKE;p.strokeCap=Paint.Cap.ROUND;p.strokeWidth=context.dp(1.5f).toFloat()
  p.color=if(ready)palette.primary.scaleAlpha(.55f) else palette.lineStrong
  if(before)canvas.drawLine(x,0f,x,y-r-context.dp(2),p)
  if(after)canvas.drawLine(x,y+r+context.dp(2),x,height.toFloat(),p)
  if(ready){p.style=Paint.Style.FILL;p.color=palette.primary.scaleAlpha(.18f);canvas.drawCircle(x,y,r+context.dp(4),p)}
  p.style=Paint.Style.FILL;p.color=if(ready)palette.primary else palette.glassStrong;canvas.drawCircle(x,y,r,p)
  p.style=Paint.Style.STROKE;p.strokeWidth=context.dp(1.2f).toFloat();p.color=if(ready)palette.primary else palette.muted;canvas.drawCircle(x,y,r,p)
  if(ready){p.color=palette.background;p.strokeWidth=context.dp(1.5f).toFloat();canvas.drawLine(x-r*.45f,y,x-r*.05f,y+r*.32f,p);canvas.drawLine(x-r*.05f,y+r*.32f,x+r*.5f,y-r*.35f,p)}
 }
}
