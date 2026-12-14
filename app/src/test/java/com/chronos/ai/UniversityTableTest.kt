package com.chronos.ai

import com.chronos.ai.ai.UniversityTable
import org.junit.Test
import org.junit.Assert.*

class UniversityTableTest {
    private fun table(s: String, times: String = UniversityTable.STANDARD) =
        UniversityTable.parse(UniversityTable.rows(s), times, 18)

    @Test fun chineseDetailAndDisjointWeeks() {
        val result = table("\uFEFF课程名称,星期,节次,周次,教室\r\n数学,星期一,第1-2节,\"1-5周,7-15周(单)\",A101")
        assertTrue(result.warnings.isEmpty())
        assertEquals(2,result.courses.size)
        assertEquals("09:40",result.courses.first().endTime)
        assertFalse(result.courses.last().isActiveInWeek(8))
        assertTrue(result.courses.last().isActiveInWeek(9))
    }

    @Test fun matrixWithWeekendAndLocation() {
        val result = table("节次\t周一\t周二\t星期天\n1-2\t数学@A101\t\t物理/2-12周(双)/B楼")
        assertEquals(2,result.courses.size)
        assertEquals(7,result.courses.last().dayOfWeek)
        assertEquals("B楼",result.courses.last().location)
        assertEquals(2,result.courses.last().weekType)
    }

    @Test fun customPeriodsAndZhengfangFields() {
        val c = table("kcmc,xqj,jcs,zcd,cdmc\n英语,3,1-2,1-18周,C3","07:50-08:35 08:45-09:30").courses.single()
        assertEquals("07:50",c.startTime)
        assertEquals("09:30",c.endTime)
    }

    @Test fun actualTimesOverrideSections() {
        val c = table("课程,周几,开始时间,结束时间,节次,地点\n化学,周六,8:15,10:10,15-16,实验楼").courses.single()
        assertEquals("08:15",c.startTime)
        assertEquals(18,c.endWeek)
    }

    @Test fun numericSpreadsheetTimes() {
        val c = table("course,day,start,end\nLab,4,0.375,0.5").courses.single()
        assertEquals("09:00",c.startTime)
        assertEquals("12:00",c.endTime)
    }

    @Test fun invalidDataNotGuessed() {
        val result = table("课程名,星期,节次\n历史,1,19-20\n体育,周八,1-2\n英语,2,3-4")
        assertEquals(2,result.warnings.size)
        assertEquals("英语",result.courses.single().courseName)
    }

    @Test fun noHeaderNoImport() {
        assertTrue(table("某高校统一认证\n用户名,密码").courses.isEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectOverlappingHours() { UniversityTable.periods("08:00-08:55 08:50-09:45") }

    @Test fun combinedColumn() {
        val c = table("课程名,上课时间,地点\n物理,周三第3-4节{第2-16周(双)},B202").courses.single()
        assertEquals("10:00",c.startTime)
        assertEquals(3,c.dayOfWeek)
        assertEquals(2,c.weekType)
        assertEquals(16,c.endWeek)
    }

    @Test fun mergedWebCell() {
        val c = table("节次\t星期一\t星期二\n1\t\"物理\n2-16周\n第1-2节\"\t").courses.single()
        assertEquals("09:40",c.endTime)
        assertEquals("物理",c.courseName)
    }

    @Test fun parityColumnCoversEveryRange() {
        val result = table("课程名,星期,节次,周次,单双周\n英语,1,1-2,\"1-6,9-16\",双周")
        assertEquals(2,result.courses.size)
        assertTrue(result.courses.all { it.weekType == 2 })
    }
}
