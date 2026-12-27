import { phrases } from './tokens'

/* English and Spanish, folded: lower case, no accents. */

const table = <T = number>(entries: Record<string, T>) => new Map(Object.entries(entries))

/** 0 is Sunday. */
export const WEEKDAYS = table({
  sunday: 0, monday: 1, tuesday: 2, wednesday: 3, thursday: 4, friday: 5, saturday: 6,
  domingo: 0, lunes: 1, martes: 2, miercoles: 3, jueves: 4, viernes: 5, sabado: 6,
})
/** Some are words of their own ("sat", "sun", "wed"): they count only with a number, a time or a word such as "by". */
export const SHORT_WEEKDAYS = table({ sun: 0, mon: 1, tue: 2, tues: 2, wed: 3, thu: 4, thur: 4, thurs: 4, fri: 5, sat: 6 })

export const ENGLISH_MONTHS = table({
  january: 1, jan: 1, february: 2, feb: 2, march: 3, mar: 3, april: 4, apr: 4, may: 5, june: 6, jun: 6, july: 7, jul: 7,
  august: 8, aug: 8, september: 9, sept: 9, sep: 9, october: 10, oct: 10, november: 11, nov: 11, december: 12, dec: 12,
})
export const MONTHS = new Map([
  ...ENGLISH_MONTHS,
  ...table({
    enero: 1, ene: 1, febrero: 2, marzo: 3, abril: 4, abr: 4, mayo: 5, junio: 6, julio: 7, agosto: 8, ago: 8,
    septiembre: 9, octubre: 10, noviembre: 11, diciembre: 12, dic: 12,
  }),
])
/** "Only 3 may be needed": the one month that is also a verb. */
export const MONTH_AND_VERB = 'may'
export const ORDINALS = new Set(['st', 'nd', 'rd', 'th', 'º'])

export const COUNTS = table({
  a: 1, an: 1, one: 1, two: 2, three: 3, four: 4, five: 5, six: 6, seven: 7,
  un: 1, una: 1, dos: 2, tres: 3, cuatro: 4, cinco: 5, seis: 6, siete: 7,
})
export type Unit = 'day' | 'week' | 'month'
export const UNITS = table<Unit>({
  day: 'day', days: 'day', dia: 'day', dias: 'day',
  week: 'week', weeks: 'week', semana: 'week', semanas: 'week',
  month: 'month', months: 'month', mes: 'month', meses: 'month',
})
export const FROM_NOW = phrases([[true, 'in|within|en|dentro de']])

/** `article`: a bare number after it is a day of the month ("el 5"). `deadline`: enough to read a short weekday. */
type Cue = { article?: boolean; deadline?: boolean }
export const CUES = phrases<Cue>([
  [{ deadline: true }, 'due|due by|due on|by|before|on|no later than'],
  [{}, 'for|this|para|para este|este|antes de'],
  [{ article: true }, 'el|para el|antes del'],
])
/** On its own the article says nothing of a deadline: "el viernes se cayó" is as bare as "friday". */
export const BARE_ARTICLE = 'el'

/** Before a time: "by noon", "friday by 5pm". */
export const TIME_DEADLINES = phrases([[true, 'due|due by|by|before|antes de las|antes de la|para las|para la']])
export const AT = phrases([[true, 'at|a las|a la']])
export const NAMED_TIMES = phrases([
  ['noon', 'noon|at noon|mediodia|a mediodia|al mediodia'],
  ['midnight', 'midnight|at midnight|medianoche|a medianoche'],
])
/** Whether an "at" is said with it: only then does the time stand without a day. */
export const isSaidAt = (word: string | undefined) => word === 'at' || word === 'a' || word === 'al'

export type DayPart = 'morning' | 'afternoon' | 'evening'
export const PART_TIMES: Record<DayPart, string> = { morning: '09:00', afternoon: '15:00', evening: '20:00' }
/** After a day: "tomorrow morning". */
export const DAY_PARTS = phrases<DayPart>([
  ['morning', 'morning|in the morning|por la manana'],
  ['afternoon', 'afternoon|in the afternoon|por la tarde|tarde'],
  ['evening', 'evening|in the evening|night|at night|por la noche|noche'],
])
/** After an hour: "a las 9 de la noche". */
export const HOUR_PARTS = phrases<DayPart>([
  ['morning', 'in the morning|de la manana|de la madrugada'],
  ['afternoon', 'in the afternoon|de la tarde'],
  ['evening', 'in the evening|at night|de la noche'],
])
/** Minutes added to the hour: "las 6 menos cuarto". */
export const QUARTERS = phrases([[30, 'y media'], [15, 'y cuarto'], [-15, 'menos cuarto']])

export type Relative = 'today' | 'tomorrow' | 'day after' | 'week end' | 'month end' | 'next week' | 'next month'
export const RELATIVES = phrases<{ day: Relative; part?: DayPart }>([
  [{ day: 'today' }, 'today|hoy|hoy mismo'],
  [{ day: 'today', part: 'afternoon' }, 'this afternoon|esta tarde'],
  [{ day: 'today', part: 'evening' }, 'tonight|this evening|esta noche'],
  [{ day: 'tomorrow' }, 'tomorrow|tmrw|tmr|manana|manana mismo'],
  [{ day: 'day after' }, 'day after tomorrow|the day after tomorrow|pasado manana'],
  [{ day: 'week end' }, 'end of week|end of the week|the end of the week'],
  [{ day: 'month end' }, 'end of month|end of the month|the end of the month|fin de mes|final de mes|finales de mes|a fin de mes|a final de mes|a finales de mes'],
  [{ day: 'next week' }, 'next week|la semana que viene|la proxima semana'],
  [{ day: 'next month' }, 'next month|mes que viene|proximo mes'],
])
/** The days that are bare: named alone they may be a plan, a memory or the name of a page. */
export const BARE_RELATIVES = new Set<Relative>(['today', 'tomorrow'])

const words = (list: string) => new Set(list.split(' '))

/** Before a day it is a past, a start, an end, a repeat or whose something is, whatever stands between. */
export const NEVER_AFTER = words(
  'every each other since from after last past until till of cada desde hasta tras pasado ultimo ultima primer primero segundo tercer not first second third st nd rd th de del',
)
/** Before a day with no word such as "by": a name ("the today view"), a place something goes to, a choice. */
export const NOT_BARE_AFTER = words(
  'the a an that any some to and or as like than only same view also black good cyber al la las los y o u ni esta una un ese aquel como con with',
)
/** After a day it is gone. */
export const PAST_AFTER = words('pasado pasada anterior last ago')
/** After a bare day in a title: the day is the name of a thing, or what the sentence is about. */
export const NAMED_BY_DAY = words(
  'view page list tab widget report meeting standup section button screen board column filter label badge chip header icon notes newsletter planning retro shift is was are isn santo es era esta fue',
)
/** After a day of the week inside a title the sentence goes on: "Call Ane friday about the keys". Another word is what the day describes: "Fix friday bug". */
export const GOES_ON = words(
  'about with without to for from at by in on before after if when unless because so then and or via a al con sin para por sobre en si cuando antes despues porque y o',
)
/** With a day or a span after it, what the line says comes back: no day in it is a deadline. */
export const EACH = words('every each cada todos todas')
/** What may stand between the two, besides a number: "every other week", "todos los días". */
export const EACH_OF = words('other single los las')
/** On a line with one of these a time that stands alone comes back too. */
export const REPEATS = words(
  'every each daily nightly hourly weekly monthly weekdays weekends mondays tuesdays wednesdays thursdays fridays saturdays sundays cada todos todas diario diaria diariamente semanal mensual',
)

/** Between two days: a range or a choice, and neither is the due date. */
export const JOINED_DAYS = words('to through until till and or a al hasta y e o u , - – — / & +')
/** The ones that also join a day to a number: "Jan 15 - 20". */
export const JOINED_NUMBERS = words('to through a al hasta - – —')

/* A repeat. */

export type Span = 'day' | 'week' | 'month' | 'year' | 'weekday' | 'weekend'
export const SPANS = phrases<Span>([
  ['day', 'day|days|dia|dias'],
  ['week', 'week|weeks|semana|semanas'],
  ['month', 'month|months|mes|meses'],
  ['year', 'year|years|ano|anos'],
  ['weekday', 'weekday|weekdays|dia laborable|dias laborables|dia habil|dias habiles|dia entre semana|dias entre semana'],
  ['weekend', 'weekend|weekends|fin de semana|fines de semana'],
])
/** As English names them in a rule, 0 is Sunday. */
export const WEEKDAY_NAMES = ['sunday', 'monday', 'tuesday', 'wednesday', 'thursday', 'friday', 'saturday']
export const MONTH_NAMES = ['january', 'february', 'march', 'april', 'may', 'june', 'july', 'august', 'september', 'october', 'november', 'december']
/** After "every": "every mondays", "every fri", "todos los sábados". */
export const REPEATED_WEEKDAYS = new Map([
  ...WEEKDAYS,
  ...SHORT_WEEKDAYS,
  ...table({ sundays: 0, mondays: 1, tuesdays: 2, wednesdays: 3, thursdays: 4, fridays: 5, saturdays: 6, domingos: 0, sabados: 6 }),
])
/** After "every", a part of the day is every day at that time. */
export const REPEATED_PARTS = table<DayPart>({
  morning: 'morning', manana: 'morning', mananas: 'morning', afternoon: 'afternoon', tarde: 'afternoon', tardes: 'afternoon',
  evening: 'evening', night: 'evening', noche: 'evening', noches: 'evening',
})
/** "Daily": each counts only at the end of a title, or with a time or a day. */
export const ADVERBS = phrases<Span>([
  ['day', 'daily|diario|a diario|diariamente'],
  ['week', 'weekly|semanalmente'],
  ['month', 'monthly|mensualmente'],
  ['year', 'yearly|annually|anualmente'],
])
/** After these a bare "daily" is a place: "scroll on daily", "a filter to weekly". */
export const NAMED_AFTER = words('on in to en')
/** "The last friday", "el segundo martes": which one of a month, counted from its end when negative. */
export const NTHS = table({
  first: 1, second: 2, third: 3, fourth: 4, last: -1,
  primer: 1, primero: 1, segundo: 2, tercer: 3, tercero: 3, cuarto: 4, ultimo: -1,
})
export const STARTING = phrases([[true, 'starting|starting on|starting from|starts|starts on|beginning|beginning on|from|desde|a partir de|a partir del|empezando']])
export const UNTIL = phrases([[true, 'until|till|through|hasta']])
export const FOR_TIMES = words('for durante')
export const TIMES = words('times veces')
/** Before "every" they make it no repeat of the issue: "the every day view", "twice every week", "the start of each day". */
export const NOT_REPEATED_AFTER = words(
  'the a an that any this each every cada no not almost nearly casi since from after before until till of desde hasta tras antes despues de del el la los las un una my our your his her their its mi tu su nuestro nuestra twice times veces least except but excepto salvo',
)
/** After a repeat each of these limits it in a way that is not read: "except", "this week", "that we deploy". */
export const LIMITS = words(
  'except but unless only not no excluding skipping until till through from starting starts beginning since during between after before at if when while or nor excepto salvo menos solo pero hasta desde durante entre despues antes si cuando mientras o ni de del of times veces am pm this next that now all whole throughout over within whenever as rest holidays este esta proximo proxima que todo toda',
)
/** These go on to limit it only when a day, a time or a number follows: "and the 15th", "in august". */
export const MAY_LIMIT = words('and y e plus on in en for by to a para & + @')
export const SAYS_MORE = words(
  'every each cada again now next another last first second third fourth rest end start lunch noon midnight weekend weekends weekdays holidays proximo ultimo primer primero segundo',
)
export const ARTICLES = words('the el la los las')
