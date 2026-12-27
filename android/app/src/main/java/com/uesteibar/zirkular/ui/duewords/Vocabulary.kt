package com.uesteibar.zirkular.ui.duewords

/* web/src/ui/dueWords/vocabulary.ts, ported one to one. English and Spanish, folded: lower case, no accents. */

/** 0 is Sunday. */
internal val WEEKDAYS = mapOf(
    "sunday" to 0, "monday" to 1, "tuesday" to 2, "wednesday" to 3, "thursday" to 4, "friday" to 5, "saturday" to 6,
    "domingo" to 0, "lunes" to 1, "martes" to 2, "miercoles" to 3, "jueves" to 4, "viernes" to 5, "sabado" to 6,
)

/** Some are words of their own ("sat", "sun", "wed"): they count only with a number, a time or a word such as "by". */
internal val SHORT_WEEKDAYS = mapOf("sun" to 0, "mon" to 1, "tue" to 2, "tues" to 2, "wed" to 3, "thu" to 4, "thur" to 4, "thurs" to 4, "fri" to 5, "sat" to 6)

internal val ENGLISH_MONTHS = mapOf(
    "january" to 1, "jan" to 1, "february" to 2, "feb" to 2, "march" to 3, "mar" to 3, "april" to 4, "apr" to 4, "may" to 5, "june" to 6, "jun" to 6, "july" to 7, "jul" to 7,
    "august" to 8, "aug" to 8, "september" to 9, "sept" to 9, "sep" to 9, "october" to 10, "oct" to 10, "november" to 11, "nov" to 11, "december" to 12, "dec" to 12,
)
internal val MONTHS = ENGLISH_MONTHS + mapOf(
    "enero" to 1, "ene" to 1, "febrero" to 2, "marzo" to 3, "abril" to 4, "abr" to 4, "mayo" to 5, "junio" to 6, "julio" to 7, "agosto" to 8, "ago" to 8,
    "septiembre" to 9, "octubre" to 10, "noviembre" to 11, "diciembre" to 12, "dic" to 12,
)

/** "Only 3 may be needed": the one month that is also a verb. */
internal const val MONTH_AND_VERB = "may"
internal val ORDINALS = setOf("st", "nd", "rd", "th", "º")

internal val COUNTS = mapOf(
    "a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7,
    "un" to 1, "una" to 1, "dos" to 2, "tres" to 3, "cuatro" to 4, "cinco" to 5, "seis" to 6, "siete" to 7,
)

/** The web's `Unit`: that name is Kotlin's own. */
internal enum class DateUnit { Day, Week, Month }

internal val UNITS = mapOf(
    "day" to DateUnit.Day, "days" to DateUnit.Day, "dia" to DateUnit.Day, "dias" to DateUnit.Day,
    "week" to DateUnit.Week, "weeks" to DateUnit.Week, "semana" to DateUnit.Week, "semanas" to DateUnit.Week,
    "month" to DateUnit.Month, "months" to DateUnit.Month, "mes" to DateUnit.Month, "meses" to DateUnit.Month,
)
internal val FROM_NOW = phrases(true to "in|within|en|dentro de")

/** [article]: a bare number after it is a day of the month ("el 5"). [deadline]: enough to read a short weekday. */
internal data class Cue(val article: Boolean = false, val deadline: Boolean = false)

internal val CUES = phrases(
    Cue(deadline = true) to "due|due by|due on|by|before|on|no later than",
    Cue() to "for|this|para|para este|este|antes de",
    Cue(article = true) to "el|para el|antes del",
)

/** On its own the article says nothing of a deadline: "el viernes se cayó" is as bare as "friday". */
internal const val BARE_ARTICLE = "el"

/** Before a time: "by noon", "friday by 5pm". */
internal val TIME_DEADLINES = phrases(true to "due|due by|by|before|antes de las|antes de la|para las|para la")
internal val AT = phrases(true to "at|a las|a la")
internal val NAMED_TIMES = phrases(
    "noon" to "noon|at noon|mediodia|a mediodia|al mediodia",
    "midnight" to "midnight|at midnight|medianoche|a medianoche",
)

/** Whether an "at" is said with it: only then does the time stand without a day. */
internal fun isSaidAt(word: String?) = word == "at" || word == "a" || word == "al"

internal enum class DayPart { Morning, Afternoon, Evening }

internal val PART_TIMES = mapOf(DayPart.Morning to "09:00", DayPart.Afternoon to "15:00", DayPart.Evening to "20:00")

/** After a day: "tomorrow morning". */
internal val DAY_PARTS = phrases(
    DayPart.Morning to "morning|in the morning|por la manana",
    DayPart.Afternoon to "afternoon|in the afternoon|por la tarde|tarde",
    DayPart.Evening to "evening|in the evening|night|at night|por la noche|noche",
)

/** After an hour: "a las 9 de la noche". */
internal val HOUR_PARTS = phrases(
    DayPart.Morning to "in the morning|de la manana|de la madrugada",
    DayPart.Afternoon to "in the afternoon|de la tarde",
    DayPart.Evening to "in the evening|at night|de la noche",
)

/** Minutes added to the hour: "las 6 menos cuarto". */
internal val QUARTERS = phrases(30 to "y media", 15 to "y cuarto", -15 to "menos cuarto")

internal enum class Relative { Today, Tomorrow, DayAfter, WeekEnd, MonthEnd, NextWeek, NextMonth }

internal data class Named(val day: Relative, val part: DayPart? = null)

internal val RELATIVES = phrases(
    Named(Relative.Today) to "today|hoy|hoy mismo",
    Named(Relative.Today, DayPart.Afternoon) to "this afternoon|esta tarde",
    Named(Relative.Today, DayPart.Evening) to "tonight|this evening|esta noche",
    Named(Relative.Tomorrow) to "tomorrow|tmrw|tmr|manana|manana mismo",
    Named(Relative.DayAfter) to "day after tomorrow|the day after tomorrow|pasado manana",
    Named(Relative.WeekEnd) to "end of week|end of the week|the end of the week",
    Named(Relative.MonthEnd) to "end of month|end of the month|the end of the month|fin de mes|final de mes|finales de mes|a fin de mes|a final de mes|a finales de mes",
    Named(Relative.NextWeek) to "next week|la semana que viene|la proxima semana",
    Named(Relative.NextMonth) to "next month|mes que viene|proximo mes",
)

/** The days that are bare: named alone they may be a plan, a memory or the name of a page. */
internal val BARE_RELATIVES = setOf(Relative.Today, Relative.Tomorrow)

private fun words(list: String) = list.split(' ').toSet()

/** Before a day it is a past, a start, an end, a repeat or whose something is, whatever stands between. */
internal val NEVER_AFTER = words(
    "every each other since from after last past until till of cada desde hasta tras pasado ultimo ultima primer primero segundo tercer not first second third st nd rd th de del",
)

/** Before a day with no word such as "by": a name ("the today view"), a place something goes to, a choice. */
internal val NOT_BARE_AFTER = words(
    "the a an that any some to and or as like than only same view also black good cyber al la las los y o u ni esta una un ese aquel como con with",
)

/** After a day it is gone. */
internal val PAST_AFTER = words("pasado pasada anterior last ago")

/** After a bare day in a title: the day is the name of a thing, or what the sentence is about. */
internal val NAMED_BY_DAY = words(
    "view page list tab widget report meeting standup section button screen board column filter label badge chip header icon notes newsletter planning retro shift is was are isn santo es era esta fue",
)

/** After a day of the week inside a title the sentence goes on: "Call Ane friday about the keys". Another word is what the day describes: "Fix friday bug". */
internal val GOES_ON = words(
    "about with without to for from at by in on before after if when unless because so then and or via a al con sin para por sobre en si cuando antes despues porque y o",
)

/** With a day or a span after it, what the line says comes back: no day in it is a deadline. */
internal val EACH = words("every each cada todos todas")

/** What may stand between the two, besides a number: "every other week", "todos los días". */
internal val EACH_OF = words("other single los las")

/** On a line with one of these a time that stands alone comes back too. */
internal val REPEATS = words(
    "every each daily nightly hourly weekly monthly weekdays weekends mondays tuesdays wednesdays thursdays fridays saturdays sundays cada todos todas diario diaria diariamente semanal mensual",
)

/** Between two days: a range or a choice, and neither is the due date. */
internal val JOINED_DAYS = words("to through until till and or a al hasta y e o u , - – — / & +")

/** The ones that also join a day to a number: "Jan 15 - 20". */
internal val JOINED_NUMBERS = words("to through a al hasta - – —")

/* A repeat. */

internal enum class Span { Day, Week, Month, Year, Weekday, Weekend }

internal val SPANS = phrases(
    Span.Day to "day|days|dia|dias",
    Span.Week to "week|weeks|semana|semanas",
    Span.Month to "month|months|mes|meses",
    Span.Year to "year|years|ano|anos",
    Span.Weekday to "weekday|weekdays|dia laborable|dias laborables|dia habil|dias habiles|dia entre semana|dias entre semana",
    Span.Weekend to "weekend|weekends|fin de semana|fines de semana",
)

/** As English names them in a rule, 0 is Sunday. */
internal val WEEKDAY_NAMES = listOf("sunday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday")
internal val MONTH_NAMES = listOf("january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december")

/** After "every": "every mondays", "every fri", "todos los sábados". */
internal val REPEATED_WEEKDAYS = WEEKDAYS + SHORT_WEEKDAYS + mapOf(
    "sundays" to 0, "mondays" to 1, "tuesdays" to 2, "wednesdays" to 3, "thursdays" to 4, "fridays" to 5, "saturdays" to 6, "domingos" to 0, "sabados" to 6,
)

/** After "every", a part of the day is every day at that time. */
internal val REPEATED_PARTS = mapOf(
    "morning" to DayPart.Morning, "manana" to DayPart.Morning, "mananas" to DayPart.Morning, "afternoon" to DayPart.Afternoon,
    "tarde" to DayPart.Afternoon, "tardes" to DayPart.Afternoon, "evening" to DayPart.Evening, "night" to DayPart.Evening,
    "noche" to DayPart.Evening, "noches" to DayPart.Evening,
)

/** "Daily": each counts only at the end of a title, or with a time or a day. */
internal val ADVERBS = phrases(
    Span.Day to "daily|diario|a diario|diariamente",
    Span.Week to "weekly|semanalmente",
    Span.Month to "monthly|mensualmente",
    Span.Year to "yearly|annually|anualmente",
)

/** After these a bare "daily" is a place: "scroll on daily", "a filter to weekly". */
internal val NAMED_AFTER = words("on in to en")

/** "The last friday", "el segundo martes": which one of a month, counted from its end when negative. */
internal val NTHS = mapOf(
    "first" to 1, "second" to 2, "third" to 3, "fourth" to 4, "last" to -1,
    "primer" to 1, "primero" to 1, "segundo" to 2, "tercer" to 3, "tercero" to 3, "cuarto" to 4, "ultimo" to -1,
)
internal val STARTING = phrases(true to "starting|starting on|starting from|starts|starts on|beginning|beginning on|from|desde|a partir de|a partir del|empezando")
internal val UNTIL = phrases(true to "until|till|through|hasta")
internal val FOR_TIMES = words("for durante")
internal val TIMES = words("times veces")

/** Before "every" they make it no repeat of the issue: "the every day view", "twice every week", "the start of each day". */
internal val NOT_REPEATED_AFTER = words(
    "the a an that any this each every cada no not almost nearly casi since from after before until till of desde hasta tras antes despues de del el la los las un una my our your his her their its mi tu su nuestro nuestra twice times veces least except but excepto salvo",
)

/** After a repeat each of these limits it in a way that is not read: "except", "this week", "that we deploy". */
internal val LIMITS = words(
    "except but unless only not no excluding skipping until till through from starting starts beginning since during between after before at if when while or nor excepto salvo menos solo pero hasta desde durante entre despues antes si cuando mientras o ni de del of times veces am pm this next that now all whole throughout over within whenever as rest holidays este esta proximo proxima que todo toda",
)

/** These go on to limit it only when a day, a time or a number follows: "and the 15th", "in august". */
internal val MAY_LIMIT = words("and y e plus on in en for by to a para & + @")
internal val SAYS_MORE = words(
    "every each cada again now next another last first second third fourth rest end start lunch noon midnight weekend weekends weekdays holidays proximo ultimo primer primero segundo",
)
internal val ARTICLES = words("the el la los las")
