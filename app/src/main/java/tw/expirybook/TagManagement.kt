package tw.expirybook

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.*
import androidx.recyclerview.widget.*
import kotlin.math.*

interface TagOrderEntry {
    val id: Long
    val name: String
    val color: Int
    val icon: String
}

data class Tag(
    override val id: Long, override val name: String, override val icon: String,
    override val color: Int, val order: Int, val groupId: Long
) : TagOrderEntry

data class TagGroup(
    override val id: Long, override val name: String, override val color: Int,
    val allowsMultiple: Boolean, val order: Int
) : TagOrderEntry {
    override val icon get() = "標籤"
}

fun Store.tagGroups(): List<TagGroup> = readableDatabase.rawQuery(
    "SELECT id,name,color,allow_multiple,sort_order FROM TagGroup ORDER BY sort_order,id", null
).use { c ->
    buildList { while(c.moveToNext()) add(TagGroup(c.getLong(0),c.getString(1),c.getInt(2),c.getInt(3)==1,c.getInt(4))) }
}

fun Store.tags(): List<Tag> = readableDatabase.rawQuery(
    "SELECT t.id,t.name,t.icon,t.color,t.sort_order,t.group_id FROM Tag t JOIN TagGroup g ON g.id=t.group_id " +
        "ORDER BY g.sort_order,g.id,t.sort_order,t.id", null
).use { c ->
    buildList { while(c.moveToNext()) add(Tag(c.getLong(0),c.getString(1),c.getString(2),c.getInt(3),c.getInt(4),c.getLong(5))) }
}

fun Store.saveTagGroup(id: Long?, name: String, color: Int, allowsMultiple: Boolean) = transaction { db ->
    val cleanName = name.trim()
    require(cleanName.isNotEmpty()) { "請輸入標籤群組名稱" }
    val groups = tagGroups()
    require(groups.none { it.id != id && it.name == cleanName }) { "標籤群組名稱已存在" }
    val values = ContentValues().apply {
        put("name", cleanName)
        put("color", color)
        put("allow_multiple", if (allowsMultiple) 1 else 0)
    }
    if (id == null) {
        values.put("sort_order", (groups.lastOrNull()?.order ?: -1) + 1)
        val groupId = db.insertOrThrow("TagGroup", null, values)
        db.insertOrThrow("Tag", null, tagValues(groupId, "其他", "標籤", color).apply { put("sort_order", 0) })
    } else {
        require(db.update("TagGroup", values, "id=?", arrayOf(id.toString())) == 1) { "找不到標籤群組" }
        if (!allowsMultiple) keepLowestTagPerItem(db, id)
    }
}

// Keep the smallest tag ID for each item without touching its tags in other groups.
private fun keepLowestTagPerItem(db: SQLiteDatabase, groupId: Long) {
    db.execSQL("""
        DELETE FROM Stuff_Tag
        WHERE tag IN (SELECT id FROM Tag WHERE group_id=?)
        AND EXISTS (
            SELECT 1 FROM Stuff_Tag other JOIN Tag t ON t.id=other.tag
            WHERE other.stuff=Stuff_Tag.stuff AND t.group_id=? AND other.tag<Stuff_Tag.tag
        )
    """.trimIndent(), arrayOf(groupId, groupId))
}

fun Store.requireGroupDeletable(id: Long) {
    val groups = tagGroups()
    require(groups.any { it.id == id }) { "找不到標籤群組" }
    require(groups.size > 1) { "不可刪除唯一的群組" }
}

fun Store.deleteTagGroup(id: Long) = transaction { db ->
    requireGroupDeletable(id)
    db.delete("TagGroup", "id=?", arrayOf(id.toString()))
}

private fun tagValues(groupId: Long, name: String, icon: String, color: Int) = ContentValues().apply {
    put("group_id", groupId)
    put("name", name)
    put("icon", icon)
    put("color", color)
}

fun Store.saveTag(groupId: Long, id: Long?, name: String, icon: String, color: Int) = transaction { db ->
    val cleanName = name.trim()
    require(cleanName.isNotEmpty()) { "請輸入標籤名稱" }
    val group = requireNotNull(tagGroups().find { it.id == groupId }) { "找不到標籤群組" }
    val tags = tags()
    val groupTags = tags.filter { it.groupId == groupId }
    require(groupTags.none { it.id != id && it.name == cleanName }) { "標籤名稱已存在" }
    val values = tagValues(groupId, cleanName, icon, color)
    if (id == null) {
        values.put("sort_order", (groupTags.lastOrNull()?.order ?: -1) + 1)
        db.insertOrThrow("Tag", null, values)
    } else {
        val existing = requireNotNull(tags.find { it.id == id }) { "找不到標籤" }
        val moving = existing.groupId != groupId
        if (moving) {
            require(tags.count { it.groupId == existing.groupId } > 1) { "不可移動群組中唯一的標籤" }
            values.put("sort_order", (groupTags.lastOrNull()?.order ?: -1) + 1)
        }
        db.update("Tag", values, "id=?", arrayOf(id.toString()))
        if (moving && !group.allowsMultiple) keepLowestTagPerItem(db, groupId)
    }
}

fun Store.requireTagDeletable(id: Long) {
    val tags = tags()
    val tag = requireNotNull(tags.find { it.id == id }) { "找不到標籤" }
    require(tags.count { it.groupId == tag.groupId } > 1) { "不可刪除群組中唯一的標籤" }
}

fun Store.deleteTag(id: Long) = transaction { db ->
    requireTagDeletable(id)
    db.delete("Tag", "id=?", arrayOf(id.toString()))
}

fun Store.reorderGroups(ids: List<Long>) = transaction { db ->
    requireOrder(ids, tagGroups())
    ids.forEachIndexed { position, id ->
        db.execSQL("UPDATE TagGroup SET sort_order=? WHERE id=?", arrayOf<Any>(position, id))
    }
}

fun Store.reorderTags(groupId: Long, ids: List<Long>) = transaction { db ->
    requireOrder(ids, tags().filter { it.groupId == groupId })
    ids.forEachIndexed { position, id ->
        db.execSQL("UPDATE Tag SET sort_order=? WHERE id=?", arrayOf<Any>(position, id))
    }
}

private fun requireOrder(ids: List<Long>, entries: List<TagOrderEntry>) {
    require(ids.size == entries.size && ids.toSet() == entries.map { it.id }.toSet()) { "排序清單已變更" }
}

fun selectItemTag(selected: Set<Long>, tagId: Long, group: TagGroup, groupTags: List<Tag>): Set<Long> {
    if (tagId in selected) return selected - tagId
    val retained = if (group.allowsMultiple) selected else selected - groupTags.map { it.id }.toSet()
    return retained + tagId
}

object TagStyles {
    const val defaultColor = -10053242
    const val defaultGroupColorName = "預設綠色"
    val icons=listOf("標籤","糖果","飲料","餅乾","冰箱","水果","藥品","保養","日用品",
        "蔬菜","肉類","魚類","雞蛋","麵包","乳製品","咖啡","茶葉","罐頭","調味料","冷凍","清潔","衣物","寵物","文具","票券")
    val colors=listOf("白色" to "#FFFFFF", "石墨" to "#404040", "灰色" to "#A6A6A6", "深藍" to "#203864", "藍色" to "#4472C4",
        "紅色" to "#C00000", "橘色" to "#ED7D31", "黃色" to "#FFC000", "綠色" to "#548235", "紫色" to "#7030A0",
        "粉紅色" to "#FF66A3", "珊瑚" to "#FF6F61", "磚紅" to "#A63D40", "蜜桃" to "#F4B183", "杏色" to "#FFE699",
        "萊姆" to "#92D050", "橄欖" to "#808000", "松綠" to "#008050", "薄荷" to "#66CC99", "青色" to "#008C95",
        "湖水" to "#00B0F0", "靛藍" to "#3F51B5", "薰衣草" to "#B4A7D6", "玫瑰" to "#C0508B", "棕色" to "#996633")
    fun lightText(color: Int): Boolean {
        fun linear(channel: Int): Double { val v=channel/255.0; return if(v<=.04045) v/12.92 else Math.pow((v+.055)/1.055,2.4) }
        val luminance=.2126*linear((color shr 16) and 255)+.7152*linear((color shr 8) and 255)+.0722*linear(color and 255)
        return luminance<.179
    }

    fun shades(color: Int): List<Pair<String, Int>> = listOf(
        "極淺色" to AtelierPalette.tint(color, .22f),
        "淺色" to AtelierPalette.tint(color, .52f),
        "主色" to color,
        "深色" to AtelierPalette.mix(color, Color.BLACK, .74f),
        "極深色" to AtelierPalette.mix(color, Color.BLACK, .47f)
    ).distinctBy { it.second }
}

/** Stable rows, continuous insertion animation and native edge scrolling while dragging. */
class TagOrderView(
    context: Context, label: String, entries: List<TagOrderEntry>, private val open: (Long)->Unit,
    private val changed: ()->Unit
) : RecyclerView(context) {
    private val order=entries.toMutableList()
    val orderedIds: List<Long> get()=order.map { it.id }
    private val accent=AtelierPalette.sage
    private val labelColor=AtelierPalette.ink
    private val subdued=AtelierPalette.muted
    private var draggingId: Long?=null
    private fun dp(n: Int)=(n*resources.displayMetrics.density).roundToInt()
    private fun tile(active: Boolean=false)=GradientDrawable().apply { setColor(if(active) AtelierPalette.tint(accent,.3f) else AtelierPalette.paper); cornerRadius=dp(18).toFloat(); if(active) setStroke(dp(1),accent) }
    private val rows=object: Adapter<Holder>() {
        init { setHasStableIds(true) }
        override fun getItemCount()=order.size
        override fun getItemId(position: Int)=order[position].id
        override fun onCreateViewHolder(parent: ViewGroup,viewType: Int)=Holder()
        override fun onBindViewHolder(holder: Holder,position: Int) { holder.bind(order[position],position) }
        override fun onBindViewHolder(holder: Holder,position: Int,payloads: MutableList<Any>) {
            if(payloads.isEmpty()) holder.bind(order[position],position) else holder.bindPosition(position)
        }
    }
    private val touch=ItemTouchHelper(object: ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN,0) {
        override fun isLongPressDragEnabled()=false
        override fun isItemViewSwipeEnabled()=false
        override fun getMoveThreshold(viewHolder: ViewHolder)=.18f
        override fun getBoundingBoxMargin()=dp(16)
        override fun onMove(recycler: RecyclerView,source: ViewHolder,target: ViewHolder): Boolean {
            val from=source.bindingAdapterPosition; val to=target.bindingAdapterPosition
            if(from==NO_POSITION || to==NO_POSITION || from==to) return false
            move(from,to); source.itemView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); return true
        }
        override fun onSwiped(viewHolder: ViewHolder,direction: Int) {}
        override fun onSelectedChanged(holder: ViewHolder?,actionState: Int) {
            super.onSelectedChanged(holder,actionState)
            if(actionState==ItemTouchHelper.ACTION_STATE_DRAG && holder!=null) {
                draggingId=holder.itemId; holder.itemView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                holder.itemView.background=tile(true)
                holder.itemView.animate().scaleX(1.025f).scaleY(1.025f).translationZ(dp(12).toFloat()).setDuration(140).start()
            }
        }
        override fun clearView(recycler: RecyclerView,holder: ViewHolder) {
            super.clearView(recycler,holder); draggingId=null
            holder.itemView.background=tile()
            holder.itemView.animate().scaleX(1f).scaleY(1f).translationZ(0f).setDuration(170).start()
        }
        override fun interpolateOutOfBoundsScroll(recycler: RecyclerView,viewSize: Int,out: Int,total: Int,elapsed: Long): Int {
            val ramp=(.25f+elapsed/1200f).coerceAtMost(1f)
            val distance=(abs(out).toFloat()/dp(80)).coerceAtMost(1f)
            return (sign(out.toFloat())*dp(2+(distance*6).roundToInt())*ramp).roundToInt().let { if(it==0) if(out<0) -1 else 1 else it }
        }
    })
    init {
        contentDescription=label
        layoutManager=LinearLayoutManager(context)
        adapter=rows
        itemAnimator=DefaultItemAnimator().apply { moveDuration=190; addDuration=140; removeDuration=140; supportsChangeAnimations=false }
        setPadding(dp(4),dp(8),dp(4),dp(8)); clipToPadding=false; isVerticalScrollBarEnabled=false
        addItemDecoration(object: ItemDecoration() {
            private val pen=android.graphics.Paint().apply { color=AtelierPalette.line; strokeWidth=dp(1).toFloat() }
            override fun onDraw(canvas: android.graphics.Canvas,parent: RecyclerView,state: State) {
                for(i in 0 until parent.childCount) { val child=parent.getChildAt(i); val y=child.bottom+child.translationY+dp(4); canvas.drawLine(dp(12).toFloat(),y,width-dp(12).toFloat(),y,pen) }
            }
        })
        touch.attachToRecyclerView(this)
    }
    private fun move(from: Int,to: Int) {
        if(from !in order.indices || to !in order.indices || from==to) return
        val item=order.removeAt(from); order.add(to,item); rows.notifyItemMoved(from,to)
        rows.notifyItemRangeChanged(min(from,to),abs(from-to)+1,"position"); changed()
    }
    private fun moveTo(holder: Holder,destination: Int) {
        val from=holder.bindingAdapterPosition
        if(from==NO_POSITION) return
        val to=destination.coerceIn(0,order.lastIndex); if(from==to) return
        val name=order[from].name; move(from,to); smoothScrollToPosition(to)
        announceForAccessibility("$name，移至第 ${to+1} 位")
    }
    private fun options(holder: Holder,anchor: View) {
        val p=holder.bindingAdapterPosition; if(p==NO_POSITION) return
        PopupMenu(context,anchor).apply {
            menu.add(0,1,0,"上移").isEnabled=p>0
            menu.add(0,2,1,"下移").isEnabled=p<order.lastIndex
            menu.add(0,3,2,"移到最上").isEnabled=p>0
            menu.add(0,4,3,"移到最下").isEnabled=p<order.lastIndex
            setOnMenuItemClickListener { item ->
                val current=holder.bindingAdapterPosition
                if(current!=NO_POSITION) moveTo(holder,when(item.itemId) { 1->current-1; 2->current+1; 3->0; else->order.lastIndex }); true
            }; show()
        }
    }
    private fun icon(name: String,label: String,color: Int=labelColor)=ImageButton(context).apply {
        setImageDrawable(LineIcon(name,color,dp(21))); contentDescription=label
        background=android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x188FA394),null,null)
        setPadding(dp(13),dp(13),dp(13),dp(13)); layoutParams=LinearLayout.LayoutParams(dp(48),dp(48))
        if(android.os.Build.VERSION.SDK_INT>=26) tooltipText=label
    }
    inner class Holder : ViewHolder(LinearLayout(context).apply {
        orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL; setPadding(dp(10),dp(12),dp(4),dp(12)); background=tile()
        layoutParams=LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT).apply { bottomMargin=dp(10) }
    }) {
        val ordinal=TextView(context).apply { textSize=11f; typeface=android.graphics.Typeface.MONOSPACE; setTextColor(subdued); gravity=Gravity.CENTER; importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        private val symbol=ImageView(context)
        private val title=TextView(context).apply { textSize=16f; setTextColor(labelColor); setPadding(dp(10),0,dp(4),0) }
        private val openButton=icon("arrow","開啟")
        private val handle=icon("drag","拖曳排序",subdued)
        init {
            val r=itemView as LinearLayout
            r.addView(ordinal,LinearLayout.LayoutParams(dp(23),-2)); r.addView(symbol,LinearLayout.LayoutParams(dp(32),dp(40)))
            r.addView(title,LinearLayout.LayoutParams(0,-2,1f)); r.addView(openButton); r.addView(handle)
            val openEntry = View.OnClickListener {
                val position = bindingAdapterPosition
                if (position != NO_POSITION) open(order[position].id)
            }
            itemView.setOnClickListener(openEntry)
            openButton.setOnClickListener(openEntry)
            handle.setOnClickListener { options(this,handle) }
            handle.setOnLongClickListener { if(bindingAdapterPosition!=NO_POSITION) touch.startDrag(this); true }
            val mouseDragThreshold = ViewConfiguration.get(context).scaledTouchSlop
            var mouseStartY = 0f
            handle.setOnTouchListener { view,event ->
                if (!event.isFromSource(InputDevice.SOURCE_MOUSE)) return@setOnTouchListener false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        mouseStartY = event.rawY
                        view.parent.requestDisallowInterceptTouchEvent(true)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (abs(event.rawY - mouseStartY) > mouseDragThreshold && bindingAdapterPosition != NO_POSITION) {
                            view.cancelLongPress()
                            view.isPressed = false
                            view.parent.requestDisallowInterceptTouchEvent(false)
                            touch.startDrag(this)
                            return@setOnTouchListener true
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.parent.requestDisallowInterceptTouchEvent(false)
                }
                false
            }
            itemView.accessibilityDelegate=object: View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View,info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host,info)
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.move_tag_up,"上移"))
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.move_tag_down,"下移"))
                }
                override fun performAccessibilityAction(host: View,action: Int,args: android.os.Bundle?): Boolean {
                    val p=bindingAdapterPosition
                    if(p!=NO_POSITION && action==R.id.move_tag_up) { moveTo(this@Holder,p-1); return true }
                    if(p!=NO_POSITION && action==R.id.move_tag_down) { moveTo(this@Holder,p+1); return true }
                    return super.performAccessibilityAction(host,action,args)
                }
            }
        }
        fun bind(tag: TagOrderEntry,position: Int) {
            ordinal.text=String.format(java.util.Locale.TAIWAN,"%02d",position+1); title.text=tag.name
            symbol.setImageDrawable(LineIcon(tag.icon,labelColor,dp(22))); symbol.background=GradientDrawable().apply { setColor(AtelierPalette.tint(tag.color,.45f)); cornerRadius=dp(20).toFloat() }; symbol.setPadding(dp(5),dp(7),dp(5),dp(7))
            val isGroup = tag is TagGroup
            openButton.setImageDrawable(LineIcon(if(isGroup) "arrow" else "edit",labelColor,dp(21)))
            openButton.contentDescription=if(isGroup) "開啟群組 ${tag.name}" else "編輯 ${tag.name}"
            if(android.os.Build.VERSION.SDK_INT>=26) openButton.tooltipText=openButton.contentDescription
            handle.contentDescription="排序選項 ${tag.name}"; if(android.os.Build.VERSION.SDK_INT>=26) handle.tooltipText="點選移動／長按拖曳"
            itemView.contentDescription="${tag.name}，第 ${position+1} 位"; itemView.background=tile(tag.id==draggingId)
        }
        fun bindPosition(position: Int) {
            ordinal.text=String.format(java.util.Locale.TAIWAN,"%02d",position+1)
            itemView.contentDescription="${order[position].name}，第 ${position+1} 位"
        }
    }
}
