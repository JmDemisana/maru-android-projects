package com.maru.study

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

enum class ErsSyncMode(val label: String, val key: String) {
    BOTH("Both", "both"),
    SCHEDULE("Schedule", "schedule"),
    GRADES("Grades", "grades");

    val includesSchedule: Boolean get() = this != GRADES
    val includesGrades: Boolean get() = this != SCHEDULE

    companion object {
        fun fromKey(key: String, fallback: ErsSyncMode = BOTH): ErsSyncMode =
            entries.firstOrNull { it.key.equals(key.trim(), ignoreCase = true) } ?: fallback
    }
}

data class ErsSubjectRecord(
    val code: String = "",
    val title: String = "",
    val faculty: String = "",
    val units: String = "",
    val section: String = "",
    val schedule: String = "",
    val prelim: String = "",
    val midterm: String = "",
    val endterm: String = "",
    val average: String = "",
    val status: String = "",
) {
    val displayName: String get() = code.ifBlank { title.ifBlank { "Subject" } }
}

data class ErsGradeTerm(
    val schoolYear: String = "",
    val term: String = "",
    val gpa: String = "",
    val subjects: List<ErsSubjectRecord> = emptyList(),
) {
    val label: String
        get() = buildList {
            if (schoolYear.isNotBlank()) add("SY ${formatErsSchoolYear(schoolYear)}")
            if (term.isNotBlank()) add(term)
        }.joinToString(" · ").ifBlank { "Term" }
}

fun formatErsSchoolYear(raw: String): String {
    val value = raw.trim()
    if (value.length == 4 && value.all { it.isDigit() }) {
        return "20${value.substring(0, 2)}-20${value.substring(2, 4)}"
    }
    return value
}

data class ErsImportResult(
    val mode: ErsSyncMode = ErsSyncMode.BOTH,
    val scheduleTerm: String = "",
    val gradesTerm: String = "",
    val schedule: List<ErsSubjectRecord> = emptyList(),
    val grades: List<ErsSubjectRecord> = emptyList(),
    val gradeHistory: List<ErsGradeTerm> = emptyList(),
) {
    val displayTerm: String
        get() = scheduleTerm.ifBlank {
            gradeHistory.firstOrNull()?.label ?: gradesTerm
        }.trim()

    fun isEmpty(): Boolean =
        (!mode.includesSchedule || schedule.isEmpty()) &&
            (!mode.includesGrades || (grades.isEmpty() && gradeHistory.isEmpty()))
}

class ErsImportException(message: String) : Exception(message)

/**
 * Turns the JSON handed back by the hidden ERS WebView into schedule entries
 * and grade solver rows.
 */
fun parseErsPayload(raw: String, fallbackMode: ErsSyncMode): ErsImportResult {
    val root = runCatching { JSONObject(raw) }.getOrElse {
        throw ErsImportException("ERS sent back a page Maru Study could not read.")
    }

    if (!root.optBoolean("ok", false)) {
        val message = root.optString("message").trim()
        throw ErsImportException(message.ifBlank { "ERS import failed. Try again." })
    }

    val parsedTerms = readErsTerms(root.optJSONArray("gradeTerms"))
    val parsedGrades = readErsRecords(root.optJSONArray("grades")).ifEmpty {
        parsedTerms.firstOrNull()?.subjects.orEmpty()
    }
    return ErsImportResult(
        mode = ErsSyncMode.fromKey(root.optString("mode"), fallbackMode),
        scheduleTerm = root.optString("scheduleTerm").trim(),
        gradesTerm = root.optString("gradesTerm").trim().ifBlank {
            parsedTerms.firstOrNull()?.label.orEmpty()
        },
        schedule = readErsRecords(root.optJSONArray("schedule")),
        grades = parsedGrades,
        gradeHistory = parsedTerms,
    )
}

/**
 * Sanitizes an ERS grade cell before sending it to the Grade Solver so
 * placeholders like "-", "INC", "DRP", or "N/A" import as blank instead of
 * breaking the numeric input.
 */
internal fun sanitizeErsGrade(raw: String): String {
    val trimmed = raw.trim()
    val numeric = trimmed.toDoubleOrNull() ?: return ""
    if (numeric < 0.0) return ""
    return normalizeGradeInput(trimmed)
}

/**
 * Builds the same change proposal the Nami flow uses, so the user still sees
 * one native confirmation sheet before anything is written to storage.
 */
fun ErsImportResult.toProposal(
    snapshot: StudySnapshot,
    selectedGradeTerm: ErsGradeTerm? = null,
): StudyChangeProposal? {
    val entries = if (mode.includesSchedule) scheduleEntries() else emptyList()
    val gradeSource = selectedGradeTerm?.subjects ?: grades
    val gradeRows = if (mode.includesGrades) {
        gradeSource.filter { it.code.isNotBlank() || it.title.isNotBlank() }
    } else {
        emptyList()
    }

    if (entries.isEmpty() && gradeRows.isEmpty()) return null

    val root = JSONObject()

    if (entries.isNotEmpty()) {
        root.put(
            "schedule",
            JSONObject().put(
                "replace",
                JSONArray().apply {
                    entries.forEach { entry ->
                        put(
                            JSONObject().apply {
                                put("day", entry.day.label)
                                put("start", formatMinute(entry.startMinute))
                                put("end", formatMinute(entry.endMinute))
                                put("courseCode", entry.courseCode)
                                put("title", entry.title)
                                put("section", entry.section)
                                put("instructor", entry.instructor)
                                put("room", entry.room)
                                put("accent", entry.accent.name)
                            },
                        )
                    }
                },
            ),
        )
    }

    if (gradeRows.isNotEmpty()) {
        root.put(
            "grades",
            JSONObject().put(
                "bulk",
                JSONArray().apply {
                    gradeRows.forEach { record ->
                        put(
                            JSONObject().apply {
                                put("course", record.title.ifBlank { record.code })
                                put("prelim", sanitizeErsGrade(record.prelim))
                                put("midterm", sanitizeErsGrade(record.midterm))
                            },
                        )
                    }
                },
            ),
        )
    }

    val base = parseStudyChange(root.toString(), snapshot) ?: return null

    val termLabel = selectedGradeTerm?.label?.ifBlank { displayTerm } ?: displayTerm
    val parts = buildList {
        add("TUP ERS")
        if (termLabel.isNotBlank()) add(termLabel)
        if (entries.isNotEmpty()) add("schedule")
        if (gradeRows.isNotEmpty()) add("grades")
    }

    return base.withTitleAndLines(
        nextTitle = "Import from TUP ERS?",
        nextLines = listOf(parts.joinToString(" · ")) + base.lines,
    )
}

data class ErsMeeting(
    val day: StudyDay,
    val startMinute: Int,
    val endMinute: Int,
    val room: String,
    val section: String,
) {
    val timeLabel: String get() = "${formatMinute(startMinute)} to ${formatMinute(endMinute)}"
}

fun ErsImportResult.withSelection(
    includeSchedule: Boolean,
    includeGrades: Boolean,
): ErsImportResult = copy(
    mode = when {
        includeSchedule && includeGrades -> ErsSyncMode.BOTH
        includeSchedule -> ErsSyncMode.SCHEDULE
        includeGrades -> ErsSyncMode.GRADES
        else -> ErsSyncMode.GRADES
    },
)

fun ErsSubjectRecord.meetings(): List<ErsMeeting> =
    parseErsSessions(schedule).flatMap { session ->
        session.days.map { day ->
            ErsMeeting(
                day = day,
                startMinute = session.startMinute,
                endMinute = session.endMinute,
                room = session.room,
                section = session.section,
            )
        }
    }

fun ErsImportResult.scheduleEntries(): List<ScheduleEntry> =
    schedule.flatMapIndexed { subjectIndex, record ->
        val accent = EntryAccent.entries[subjectIndex % EntryAccent.entries.size]
        val sessions = parseErsSessions(record.schedule)
        sessions.flatMapIndexed { sessionIndex, session ->
            session.days.map { day ->
                ScheduleEntry(
                    id = "ers-$subjectIndex-$sessionIndex-${day.name.lowercase(Locale.US)}-${session.startMinute}",
                    day = day,
                    startMinute = session.startMinute,
                    endMinute = session.endMinute,
                    courseCode = record.code,
                    title = record.title,
                    section = session.section,
                    instructor = record.faculty,
                    room = session.room,
                    accent = accent,
                )
            }
        }
    }

private data class ErsSession(
    val days: List<StudyDay>,
    val startMinute: Int,
    val endMinute: Int,
    val room: String,
    val section: String,
)

private val ersTimeRange = Regex(
    """(\d{1,2}:\d{2}\s*(?:AM|PM))\s*-\s*(\d{1,2}:\d{2}\s*(?:AM|PM))""",
    RegexOption.IGNORE_CASE,
)
private val ersTrailingDayChain = Regex("""(?:^|\s)([A-Za-z]+(?:\s*[/,]\s*[A-Za-z]+|-[A-Za-z]+)*)\s*$""")
private val ersTrailingDayChainNoSlash = Regex("""(?:^|[\s/])([A-Za-z]+(?:\s*,\s*[A-Za-z]+|-[A-Za-z]+)*)\s*$""")
private val ersTrailingWord = Regex("""([A-Za-z]+)\s*$""")
private val ersExtraSpaces = Regex("""\s+""")

private val ersDayWordTokens = listOf(
    "MONDAY" to StudyDay.MONDAY,
    "TUESDAY" to StudyDay.TUESDAY,
    "WEDNESDAY" to StudyDay.WEDNESDAY,
    "THURSDAY" to StudyDay.THURSDAY,
    "FRIDAY" to StudyDay.FRIDAY,
    "SATURDAY" to StudyDay.SATURDAY,
    "SUNDAY" to StudyDay.SUNDAY,
    "THURS" to StudyDay.THURSDAY,
    "THUR" to StudyDay.THURSDAY,
    "TUES" to StudyDay.TUESDAY,
    "WEDS" to StudyDay.WEDNESDAY,
    "MON" to StudyDay.MONDAY,
    "TUE" to StudyDay.TUESDAY,
    "WED" to StudyDay.WEDNESDAY,
    "THU" to StudyDay.THURSDAY,
    "FRI" to StudyDay.FRIDAY,
    "SAT" to StudyDay.SATURDAY,
    "SUN" to StudyDay.SUNDAY,
    "TH" to StudyDay.THURSDAY,
    "SU" to StudyDay.SUNDAY,
)

private fun isPureDayToken(raw: String): Boolean {
    val value = raw.trim().uppercase(Locale.US)
    if (value.isEmpty()) return false
    var index = 0
    while (index < value.length) {
        val matched = ersDayWordTokens.firstOrNull { (token, _) ->
            value.startsWith(token, index)
        }
        if (matched != null) {
            index += matched.first.length
            continue
        }
        when (value[index]) {
            'M', 'T', 'W', 'F', 'S' -> index++
            else -> return false
        }
    }
    return true
}

/**
 * ERS crams every meeting of a subject into one cell, for example:
 * `BSECE-V-4A-V - BSECE-V-4A-V - M 01:00PM-04:45PM ECE LAB 2/TH 01:00PM-04:45PM 31`
 */
private fun parseErsSessions(raw: String): List<ErsSession> {
    val text = raw.trim()
    if (text.isEmpty()) return emptyList()

    val matches = ersTimeRange.findAll(text).toList()
    if (matches.isEmpty()) return emptyList()

    val dayStarts = IntArray(matches.size)
    val dayTokens = arrayOfNulls<String>(matches.size)

    matches.forEachIndexed { index, match ->
        val chunkStart = if (index == 0) 0 else matches[index - 1].range.last + 1
        val before = text.substring(chunkStart, match.range.first)

        // Between consecutive time ranges, "/" typically separates the previous
        // session's room from the next session's day token (e.g. "ECE LAB 2/TH").
        val regex = if (index == 0) ersTrailingDayChain else ersTrailingDayChainNoSlash
        val candidate = regex.find(before)
        val validChain = candidate?.takeIf { found ->
            val segments = found.groupValues[1].split('/', ',', '-').map { it.trim() }
            segments.isNotEmpty() && segments.all(::isPureDayToken)
        }
        val chosen = validChain ?: ersTrailingWord.find(before)
        val tokenGroup = chosen?.groups?.get(1)

        dayStarts[index] = if (tokenGroup == null) match.range.first else chunkStart + tokenGroup.range.first
        dayTokens[index] = tokenGroup?.value?.trim().orEmpty()
    }

    val section = text.substring(0, dayStarts[0])
        .split(" - ")
        .firstOrNull()
        ?.trim()
        ?.takeIf { it.length in 2..24 && it.contains("-") }
        .orEmpty()

    val sessions = mutableListOf<ErsSession>()

    matches.forEachIndexed { index, match ->
        val days = parseErsDayToken(dayTokens[index].orEmpty())
        if (days.isEmpty()) return@forEachIndexed

        val start = parseTimeToMinute(match.groupValues[1]) ?: return@forEachIndexed
        val end = parseTimeToMinute(match.groupValues[2]) ?: return@forEachIndexed
        if (end <= start) return@forEachIndexed

        val roomEnd = if (index + 1 < matches.size) dayStarts[index + 1] else text.length
        val from = match.range.last + 1
        val room = if (roomEnd > from) {
            text.substring(from, roomEnd)
                .trim()
                .trim('/', '-', ' ')
                .replace(ersExtraSpaces, " ")
        } else {
            ""
        }

        sessions += ErsSession(
            days = days,
            startMinute = start,
            endMinute = end,
            room = room,
            section = section,
        )
    }

    return sessions
}

internal fun parseErsDayToken(token: String): List<StudyDay> {
    val normalized = token.trim().uppercase(Locale.US)
    if (normalized.isEmpty()) return emptyList()

    val days = mutableListOf<StudyDay>()
    val parts = normalized.split('/', ',', '-', ' ').filter { it.isNotBlank() }

    parts.forEach { value ->
        var index = 0
        while (index < value.length) {
            val matched = ersDayWordTokens.firstOrNull { (word, _) ->
                value.startsWith(word, index)
            }
            if (matched != null) {
                days += matched.second
                index += matched.first.length
                continue
            }
            when (value[index]) {
                'M' -> days += StudyDay.MONDAY
                'T' -> days += StudyDay.TUESDAY
                'W' -> days += StudyDay.WEDNESDAY
                'F' -> days += StudyDay.FRIDAY
                'S' -> days += StudyDay.SATURDAY
            }
            index++
        }
    }

    return days.distinct()
}

private fun readErsTerms(array: JSONArray?): List<ErsGradeTerm> {
    if (array == null) return emptyList()

    return buildList {
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val subjects = readErsRecords(item.optJSONArray("subjects"))
            if (subjects.isEmpty()) continue
            add(
                ErsGradeTerm(
                    schoolYear = item.optString("schoolYear").trim(),
                    term = item.optString("term").trim(),
                    gpa = item.optString("gpa").trim(),
                    subjects = subjects,
                ),
            )
        }
    }
}

private fun readErsRecords(array: JSONArray?): List<ErsSubjectRecord> {    if (array == null) return emptyList()

    return buildList {
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val record = ErsSubjectRecord(
                code = item.optString("code").trim(),
                title = item.optString("title").trim(),
                faculty = item.optString("faculty").trim(),
                units = item.optString("units").trim(),
                section = item.optString("section").trim(),
                schedule = item.optString("schedule").trim(),
                prelim = item.optString("prelim").trim(),
                midterm = item.optString("midterm").trim(),
                endterm = item.optString("endterm").trim(),
                average = item.optString("average").trim(),
                status = item.optString("status").trim(),
            )
            if (record.code.isBlank() && record.title.isBlank()) continue
            add(record)
        }
    }
}
