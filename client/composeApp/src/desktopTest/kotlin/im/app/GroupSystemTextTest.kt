package im.app

import kotlin.test.Test
import kotlin.test.assertEquals

/** 群系统消息 JSON 载荷 → 可读文案（未知类型 / 非 JSON 原样显示，不能崩） */
class GroupSystemTextTest {
    @Test
    fun readableGroupSystemMessages() {
        assertEquals("张三 加入了群聊", groupSystemText("""{"type":"member_added","uid":"u2","name":"张三"}"""))
        assertEquals("成员 123456 加入了群聊", groupSystemText("""{"type":"member_added","uid":"x123456"}"""))
        assertEquals("张三 被移出群聊", groupSystemText("""{"type":"member_kicked","uid":"u2","name":"张三"}"""))
        assertEquals("张三 退出了群聊", groupSystemText("""{"type":"member_left","uid":"u2","name":"张三"}"""))
        assertEquals("群名称已改为「新群」", groupSystemText("""{"type":"group_renamed","name":"新群"}"""))
        assertEquals("李四 被设为管理员", groupSystemText("""{"type":"role_changed","name":"李四","role":"admin"}"""))
        assertEquals("李四 被取消管理员", groupSystemText("""{"type":"role_changed","name":"李四","role":"member"}"""))
        assertEquals("王五 成为新群主", groupSystemText("""{"type":"owner_transferred","name":"王五"}"""))
        assertEquals("群公告已更新", groupSystemText("""{"type":"announcement_updated"}"""))
        assertEquals("not json", groupSystemText("not json"))
        assertEquals("{}", groupSystemText("{}"))
    }
}
