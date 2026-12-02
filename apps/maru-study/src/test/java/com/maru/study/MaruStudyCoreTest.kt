package com.maru.study

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class MaruStudyCoreTest {

    @Test
    fun parseErsDayToken_avoidsPhantomSaturdaysOnAbbreviations() {
        assertEquals(listOf(StudyDay.THURSDAY), parseErsDayToken("THURS"))
        assertEquals(listOf(StudyDay.TUESDAY), parseErsDayToken("TUES"))
        assertEquals(listOf(StudyDay.WEDNESDAY), parseErsDayToken("WEDS"))
        assertEquals(listOf(StudyDay.WEDNESDAY), parseErsDayToken("WEDNESDAY"))
        assertEquals(listOf(StudyDay.TUESDAY, StudyDay.THURSDAY), parseErsDayToken("TTH"))
        assertEquals(listOf(StudyDay.TUESDAY, StudyDay.THURSDAY), parseErsDayToken("T-TH"))
        assertEquals(listOf(StudyDay.MONDAY, StudyDay.WEDNESDAY, StudyDay.FRIDAY), parseErsDayToken("M/W/F"))
        assertEquals(listOf(StudyDay.SUNDAY), parseErsDayToken("SUN"))
        assertEquals(listOf(StudyDay.SATURDAY), parseErsDayToken("SAT"))
    }

    @Test
    fun ersScheduleMeetings_handlesMultiSessionAndRoomSlashes() {
        val record = ErsSubjectRecord(
            code = "ECE412",
            title = "Feedback Control",
            schedule = "BSECE-V-4A-V - BSECE-V-4A-V - M 01:00PM-04:45PM ECE LAB 2/TH 01:00PM-04:45PM 31",
        )
        val meetings = record.meetings()
        assertEquals(2, meetings.size)
        assertEquals(StudyDay.MONDAY, meetings[0].day)
        assertEquals(13 * 60, meetings[0].startMinute)
        assertEquals(16 * 60 + 45, meetings[0].endMinute)
        assertEquals("ECE LAB 2", meetings[0].room)
        assertEquals("BSECE-V-4A-V", meetings[0].section)

        assertEquals(StudyDay.THURSDAY, meetings[1].day)
        assertEquals(13 * 60, meetings[1].startMinute)
        assertEquals(16 * 60 + 45, meetings[1].endMinute)
        assertEquals("31", meetings[1].room)
    }

    @Test
    fun ersScheduleMeetings_handlesSlashDayListsBeforeFirstTime() {
        val record = ErsSubjectRecord(
            code = "MATH101",
            title = "Calculus",
            schedule = "BSECE-1A - M/W/F 08:00AM-09:30AM RM 204",
        )
        val meetings = record.meetings()
        assertEquals(listOf(StudyDay.MONDAY, StudyDay.WEDNESDAY, StudyDay.FRIDAY), meetings.map { it.day })
        assertTrue(meetings.all { it.room == "RM 204" && it.section == "BSECE-1A" })

        val multi = ErsSubjectRecord(
            code = "ECE415",
            title = "DSP",
            schedule = "BSECE-4A - M 08:00AM-10:00AM LAB 1/T-TH 01:00PM-02:30PM RM 31",
        )
        val multiMeetings = multi.meetings()
        assertEquals(listOf(StudyDay.MONDAY, StudyDay.TUESDAY, StudyDay.THURSDAY), multiMeetings.map { it.day })
        assertEquals("LAB 1", multiMeetings[0].room)
        assertEquals("RM 31", multiMeetings[1].room)
        assertEquals("RM 31", multiMeetings[2].room)
    }

    @Test
    fun sanitizeErsGrade_clearsNonNumericPlaceholders() {
        assertEquals("1.75", sanitizeErsGrade(" 1.75 "))
        assertEquals("8.5", sanitizeErsGrade("8.5"))
        assertEquals("", sanitizeErsGrade("-"))
        assertEquals("", sanitizeErsGrade("INC"))
        assertEquals("", sanitizeErsGrade("N/A"))
        assertEquals("", sanitizeErsGrade(""))
    }

    @Test
    fun gradeSolverMath_computesExpectedRequiredEndterm() {
        assertEquals(4.6, computeRequiredEndterm("", "")!!, 0.001)
        assertEquals(4.6, computeRequiredEndterm("5.0", "5.0")!!, 0.001)
        assertEquals(10.0, computeRequiredEndterm("0", "0")!!, 0.001)
        assertTrue(computeRequiredEndterm("9.0", "9.0")!! <= 0.0)
        assertNull(computeRequiredEndterm(".", "5.0"))
        assertEquals("You Already Passed!", formatRequiredEndterm(0.0))
        assertEquals("--", formatRequiredEndterm(null))
    }

    @Test
    fun reminderRequestCodes_doNotCollideForAdjacentIds() {
        val codeAOffset1 = MaruReminders.classRequestCode("ai-1700000000000-0", 1)
        val codeBOffset0 = MaruReminders.classRequestCode("ai-1700000000000-1", 0)
        assertNotEquals(codeAOffset1, codeBOffset0)

        val classCode = MaruReminders.classRequestCode("same-id", 0)
        val taskCode = MaruReminders.taskRequestCode("same-id")
        assertNotEquals(classCode, taskCode)
    }

    @Test
    fun examSortingAndParsing_worksCleanly() {
        val e1 = ExamEntry(id = "1", title = "Later", date = "2026-12-15", start = "13:00", end = "15:00")
        val e2 = ExamEntry(id = "2", title = "Earlier", date = "2026-12-15", start = "09:00", end = "11:00")
        val e3 = ExamEntry(id = "3", title = "Unscheduled", date = "")
        val sorted = listOf(e3, e1, e2).sortedExams()
        assertEquals(listOf("2", "1", "3"), sorted.map { it.id })
        assertEquals("9:00 AM - 11:00 AM", examTimeRange("09:00", "11:00"))
    }

    @Test
    fun sundayClasses_areSupportedInScheduleAndUpcoming() {
        val sunday = LocalDate.of(2026, 12, 6) // Sunday
        val entry = ScheduleEntry(
            id = "nstp-1",
            day = StudyDay.SUNDAY,
            startMinute = 8 * 60,
            endMinute = 11 * 60,
            title = "NSTP",
        )
        val doc = ScheduleDocument(entries = listOf(entry))
        val upcoming = findUpcomingClass(doc, now = LocalTime.of(7, 30), today = sunday)
        assertEquals("NSTP", upcoming?.entry?.title)
        assertEquals(0, upcoming?.dayOffset)
        assertEquals(30, upcoming?.startsInMinutes)
    }

    @Test
    fun ersGradeColor_followsTupFivePassingTenHighestScale() {
        assertEquals(MaruSuccess, ersGradeColor("10.0"))
        assertEquals(MaruSuccess, ersGradeColor("8.5"))
        assertEquals(MaruSuccess, ersGradeColor("5.0"))
        assertEquals(ErsAmber, ersGradeColor("4.5"))
        assertEquals(MaruDanger, ersGradeColor("3.0"))
        assertEquals(MaruDanger, ersGradeColor("4.5", "Failed"))
        assertEquals(MaruSuccess, ersGradeColor("5.0", "Passed"))
        assertEquals(ErsAmber, ersGradeColor("", "INC"))
    }
}
