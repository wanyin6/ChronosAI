package com.chronos.ai.ui.theme

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

/** A landscape drawn at the actual card size; the left side stays clear for type. */
@Composable
fun Horizon(kicker: String, title: String, caption: String, evening: Boolean = false) {
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(
        Brush.linearGradient(if (evening) listOf(Color(0xFF132740),Color(0xFF3E537A))
            else listOf(Color(0xFF093D40),Color(0xFF20746E))))) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            val center = Offset(w*.817f,h*.36f)
            val radius = minOf(w*.087f,h*.19f)
            val sun = if (evening) Color(0xFFFFE8BF) else Color(0xFFFFC383)
            for (n in 2..5) drawCircle(sun.copy(alpha=.13f), radius*n*.76f, center, style=Stroke(1.dp.toPx()))
            drawCircle(sun,radius,center)
            if (evening) drawCircle(Color(0xFF334B6C),radius*.83f,center-Offset(radius*.36f,radius*.28f))
            val far = Path().apply {
                moveTo(w*.13f,h)
                cubicTo(w*.55f,h*.96f,w*.70f,h*.39f,w,h*.57f)
                lineTo(w,h); close()
            }
            drawPath(far, if (evening) Color(0xFF537294) else Color(0xFF52988B))
            val near = Path().apply {
                moveTo(0f,h)
                cubicTo(w*.25f,h*.79f,w*.55f,h*1.19f,w,h*.44f)
                lineTo(w,h); close()
            }
            drawPath(near, if (evening) Color(0xFF223951) else Color(0xFF0E5354))
            drawRect(Brush.horizontalGradient(listOf(Color(0x99112730),Color.Transparent),endX=w*.79f))
        }
        Column(Modifier.fillMaxWidth(.75f).padding(start=22.dp,top=22.dp,bottom=26.dp,end=8.dp)) {
            Text(kicker,color=Color(0xFFD4EEE6),fontSize=12.sp,letterSpacing=1.sp,fontWeight=FontWeight.Medium)
            Spacer(Modifier.height(10.dp))
            Text(title,color=Color.White,fontSize=24.sp,lineHeight=31.sp,fontWeight=FontWeight.Bold,maxLines=3,overflow=TextOverflow.Ellipsis)
            Spacer(Modifier.height(7.dp))
            Text(caption,color=Color(0xFFE5F4F0),style=MaterialTheme.typography.bodySmall)
        }
    }
}
