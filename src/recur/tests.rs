use jiff::civil::date;

use super::*;

const TZ: &str = "Europe/Madrid";

fn local(y: i16, mo: i8, d: i8, h: i8, mi: i8) -> i64 {
    date(y, mo, d)
        .at(h, mi, 0, 0)
        .to_zoned(TimeZone::get(TZ).unwrap())
        .unwrap()
        .timestamp()
        .as_millisecond()
}

/// Monday 21 December 2026, 10:07 in Madrid.
fn now() -> i64 {
    local(2026, 12, 21, 10, 7)
}

fn day(y: i16, mo: i8, d: i8) -> i64 {
    local(y, mo, d, 0, 0)
}

/// The rule, its kind, its sentence and its next five periods, as a preview shows them.
fn preview(text: &str) -> (String, RuleKind, String, Vec<i64>) {
    let plan = plan(text, TZ, None, now()).unwrap_or_else(|e| panic!("{text}: {e:?}"));
    let next = plan
        .schedule
        .periods_from(now())
        .take(PREVIEW_PERIODS)
        .collect();
    (plan.rule, plan.kind, plan.schedule.sentence(), next)
}

fn refused(text: &str) -> String {
    match plan(text, TZ, None, now()) {
        Err(Error::Invalid(message)) => message,
        other => panic!(
            "{text}: expected a teaching error, got {:?}",
            other.map(|p| p.rule)
        ),
    }
}

#[test]
fn every_english_phrase_of_the_contract_reads() {
    let rrule = RuleKind::Rrule;
    let cases: Vec<(&str, &str, &str, Vec<i64>)> = vec![
        (
            "every day",
            "FREQ=DAILY",
            "Every day at 00:00",
            vec![
                day(2026, 12, 22),
                day(2026, 12, 23),
                day(2026, 12, 24),
                day(2026, 12, 25),
                day(2026, 12, 26),
            ],
        ),
        (
            "every day at 9",
            "FREQ=DAILY;BYHOUR=9;BYMINUTE=0",
            "Every day at 09:00",
            (22..=26).map(|d| local(2026, 12, d, 9, 0)).collect(),
        ),
        (
            "daily at 18:30",
            "FREQ=DAILY;BYHOUR=18;BYMINUTE=30",
            "Every day at 18:30",
            (21..=25).map(|d| local(2026, 12, d, 18, 30)).collect(),
        ),
        (
            "every weekday at 09:00",
            "FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR;BYHOUR=9;BYMINUTE=0",
            "Every weekday at 09:00",
            vec![
                local(2026, 12, 22, 9, 0),
                local(2026, 12, 23, 9, 0),
                local(2026, 12, 24, 9, 0),
                local(2026, 12, 25, 9, 0),
                local(2026, 12, 28, 9, 0),
            ],
        ),
        (
            "every weekend",
            "FREQ=WEEKLY;BYDAY=SA,SU",
            "Every Saturday and Sunday at 00:00",
            vec![
                day(2026, 12, 26),
                day(2026, 12, 27),
                day(2027, 1, 2),
                day(2027, 1, 3),
                day(2027, 1, 9),
            ],
        ),
        (
            "every monday",
            "FREQ=WEEKLY;BYDAY=MO",
            "Every Monday at 00:00",
            vec![
                day(2026, 12, 28),
                day(2027, 1, 4),
                day(2027, 1, 11),
                day(2027, 1, 18),
                day(2027, 1, 25),
            ],
        ),
        (
            "every monday and thursday at 8:30",
            "FREQ=WEEKLY;BYDAY=MO,TH;BYHOUR=8;BYMINUTE=30",
            "Every Monday and Thursday at 08:30",
            vec![
                local(2026, 12, 24, 8, 30),
                local(2026, 12, 28, 8, 30),
                local(2026, 12, 31, 8, 30),
                local(2027, 1, 4, 8, 30),
                local(2027, 1, 7, 8, 30),
            ],
        ),
        (
            "every 2 weeks on friday",
            "FREQ=WEEKLY;INTERVAL=2;BYDAY=FR",
            "Every 2 weeks on Friday at 00:00",
            vec![
                day(2026, 12, 25),
                day(2027, 1, 8),
                day(2027, 1, 22),
                day(2027, 2, 5),
                day(2027, 2, 19),
            ],
        ),
        (
            "every 3 days",
            "FREQ=DAILY;INTERVAL=3",
            "Every 3 days at 00:00",
            vec![
                day(2026, 12, 24),
                day(2026, 12, 27),
                day(2026, 12, 30),
                day(2027, 1, 2),
                day(2027, 1, 5),
            ],
        ),
        (
            "every month on the 1st",
            "FREQ=MONTHLY;BYMONTHDAY=1",
            "Every month on the 1st at 00:00",
            (1..=5).map(|m| day(2027, m, 1)).collect(),
        ),
        (
            "every month on the last day",
            "FREQ=MONTHLY;BYMONTHDAY=-1",
            "Every month on the last day at 00:00",
            vec![
                day(2026, 12, 31),
                day(2027, 1, 31),
                day(2027, 2, 28),
                day(2027, 3, 31),
                day(2027, 4, 30),
            ],
        ),
        (
            "the 2nd tuesday of every month",
            "FREQ=MONTHLY;BYDAY=2TU",
            "The 2nd Tuesday of every month at 00:00",
            vec![
                day(2027, 1, 12),
                day(2027, 2, 9),
                day(2027, 3, 9),
                day(2027, 4, 13),
                day(2027, 5, 11),
            ],
        ),
        (
            "every year on 20 march",
            "FREQ=YEARLY;BYMONTH=3;BYMONTHDAY=20",
            "Every year on 20 March at 00:00",
            (2027..=2031).map(|y| day(y, 3, 20)).collect(),
        ),
        (
            "every quarter",
            "FREQ=MONTHLY;BYMONTH=1,4,7,10;BYMONTHDAY=1",
            "Every quarter on the 1st at 00:00",
            vec![
                day(2027, 1, 1),
                day(2027, 4, 1),
                day(2027, 7, 1),
                day(2027, 10, 1),
                day(2028, 1, 1),
            ],
        ),
        (
            "every hour",
            "FREQ=HOURLY",
            "Every hour",
            (11..=15).map(|h| local(2026, 12, 21, h, 0)).collect(),
        ),
        (
            "every 15 minutes",
            "FREQ=MINUTELY;INTERVAL=15",
            "Every 15 minutes",
            vec![
                local(2026, 12, 21, 10, 15),
                local(2026, 12, 21, 10, 30),
                local(2026, 12, 21, 10, 45),
                local(2026, 12, 21, 11, 0),
                local(2026, 12, 21, 11, 15),
            ],
        ),
        (
            "every day until 31 march",
            "FREQ=DAILY;UNTIL=20270331",
            "Every day at 00:00, until 31 March 2027",
            (22..=26).map(|d| day(2026, 12, d)).collect(),
        ),
        (
            "every week for 10 times",
            "FREQ=WEEKLY;COUNT=10",
            "Every week on Monday at 00:00, 10 times",
            vec![
                day(2026, 12, 28),
                day(2027, 1, 4),
                day(2027, 1, 11),
                day(2027, 1, 18),
                day(2027, 1, 25),
            ],
        ),
        (
            "every monday starting 5 jan",
            "FREQ=WEEKLY;BYDAY=MO",
            "Every Monday at 00:00",
            vec![
                day(2027, 1, 11),
                day(2027, 1, 18),
                day(2027, 1, 25),
                day(2027, 2, 1),
                day(2027, 2, 8),
            ],
        ),
    ];
    for (text, rule, sentence, next) in cases {
        assert_eq!(
            preview(text),
            (rule.to_string(), rrule, sentence.to_string(), next),
            "{text}"
        );
    }
}

#[test]
fn a_start_in_the_text_becomes_the_start() {
    let plan = plan("every monday starting 5 jan", TZ, None, now()).unwrap();

    assert_eq!(plan.starts_at, day(2027, 1, 5));
}

#[test]
fn a_start_given_twice_is_refused() {
    let message = match plan("every monday starting 5 jan", TZ, Some(now()), now()) {
        Err(Error::Invalid(message)) => message,
        other => panic!("expected a teaching error, got {:?}", other.map(|p| p.rule)),
    };

    assert!(message.contains("starts_at"), "{message}");
}

#[test]
fn cron_stays_cron_and_reads_in_the_zone() {
    let cases: Vec<(&str, &str, Vec<i64>)> = vec![
        (
            "0 9 * * 1-5",
            "Every weekday at 09:00",
            vec![
                local(2026, 12, 22, 9, 0),
                local(2026, 12, 23, 9, 0),
                local(2026, 12, 24, 9, 0),
                local(2026, 12, 25, 9, 0),
                local(2026, 12, 28, 9, 0),
            ],
        ),
        (
            "*/30 9-17 * * 1-5",
            "Every 30 minutes from 09:00 to 17:30 on weekdays",
            vec![
                local(2026, 12, 21, 10, 30),
                local(2026, 12, 21, 11, 0),
                local(2026, 12, 21, 11, 30),
                local(2026, 12, 21, 12, 0),
                local(2026, 12, 21, 12, 30),
            ],
        ),
        (
            "30 8 1,15 * *",
            "Every month on the 1st and 15th at 08:30",
            vec![
                local(2027, 1, 1, 8, 30),
                local(2027, 1, 15, 8, 30),
                local(2027, 2, 1, 8, 30),
                local(2027, 2, 15, 8, 30),
                local(2027, 3, 1, 8, 30),
            ],
        ),
        (
            // Day of month and day of week both set: either one matches.
            "0 0 1 * mon",
            "Every month on the 1st, or every Monday, at 00:00",
            vec![
                day(2026, 12, 28),
                day(2027, 1, 1),
                day(2027, 1, 4),
                day(2027, 1, 11),
                day(2027, 1, 18),
            ],
        ),
        (
            "0 12 * jan,jul sun",
            "Every Sunday at 12:00 in January and July",
            vec![
                local(2027, 1, 3, 12, 0),
                local(2027, 1, 10, 12, 0),
                local(2027, 1, 17, 12, 0),
                local(2027, 1, 24, 12, 0),
                local(2027, 1, 31, 12, 0),
            ],
        ),
    ];
    for (text, sentence, next) in cases {
        assert_eq!(
            preview(text),
            (text.to_string(), RuleKind::Cron, sentence.to_string(), next),
            "{text}"
        );
    }
}

#[test]
fn an_rrule_reads_with_or_without_its_prefix() {
    let cases: Vec<(&str, &str, &str, Vec<i64>)> = vec![
        (
            "RRULE:FREQ=WEEKLY;BYDAY=MO;BYHOUR=9",
            "FREQ=WEEKLY;BYDAY=MO;BYHOUR=9",
            "Every Monday at 09:00",
            vec![
                local(2026, 12, 28, 9, 0),
                local(2027, 1, 4, 9, 0),
                local(2027, 1, 11, 9, 0),
                local(2027, 1, 18, 9, 0),
                local(2027, 1, 25, 9, 0),
            ],
        ),
        (
            "freq=monthly;byday=-1fr",
            "FREQ=MONTHLY;BYDAY=-1FR",
            "The last Friday of every month at 00:00",
            vec![
                day(2026, 12, 25),
                day(2027, 1, 29),
                day(2027, 2, 26),
                day(2027, 3, 26),
                day(2027, 4, 30),
            ],
        ),
        (
            "FREQ=MONTHLY;BYDAY=MO,TU,WE,TH,FR;BYSETPOS=-1",
            "FREQ=MONTHLY;BYDAY=MO,TU,WE,TH,FR;BYSETPOS=-1",
            "Every month on the last of its weekdays at 00:00",
            vec![
                day(2026, 12, 31),
                day(2027, 1, 29),
                day(2027, 2, 26),
                day(2027, 3, 31),
                day(2027, 4, 30),
            ],
        ),
        (
            "FREQ=DAILY;INTERVAL=2;BYHOUR=8,20;BYMINUTE=0;COUNT=3",
            "FREQ=DAILY;INTERVAL=2;COUNT=3;BYHOUR=8,20;BYMINUTE=0",
            "Every 2 days at 08:00 and 20:00, 3 times",
            vec![
                local(2026, 12, 21, 20, 0),
                local(2026, 12, 23, 8, 0),
                local(2026, 12, 23, 20, 0),
            ],
        ),
        (
            "FREQ=HOURLY;INTERVAL=2;BYMINUTE=30;UNTIL=20261221T150000Z",
            "FREQ=HOURLY;INTERVAL=2;UNTIL=20261221T150000Z;BYMINUTE=30",
            "Every 2 hours at minute 30, until 21 December 2026 at 16:00",
            vec![
                local(2026, 12, 21, 10, 30),
                local(2026, 12, 21, 12, 30),
                local(2026, 12, 21, 14, 30),
            ],
        ),
    ];
    for (text, rule, sentence, next) in cases {
        assert_eq!(
            preview(text),
            (
                rule.to_string(),
                RuleKind::Rrule,
                sentence.to_string(),
                next
            ),
            "{text}"
        );
    }
}

#[test]
fn a_rule_faster_than_fifteen_minutes_is_refused() {
    for text in [
        "every 10 minutes",
        "every minute",
        "*/5 * * * *",
        "0,10 9 * * *",
        "FREQ=MINUTELY;INTERVAL=5",
        "FREQ=DAILY;BYHOUR=9;BYMINUTE=0,10",
    ] {
        let message = refused(text);
        assert!(message.contains("15 minutes"), "{text}: {message}");
    }
    preview("every 15 minutes");
    preview("*/15 * * * *");
}

#[test]
fn a_rule_that_never_happens_is_refused() {
    for text in [
        "0 0 30 2 *",
        "FREQ=YEARLY;BYMONTH=2;BYMONTHDAY=30",
        "FREQ=DAILY;UNTIL=20200101",
    ] {
        let message = refused(text);
        assert!(message.contains("never"), "{text}: {message}");
    }
}

#[test]
fn a_text_not_understood_from_its_first_word_is_named_once() {
    let message = refused("whenever it rains");
    assert!(
        message.starts_with("could not understand \"whenever it rains\". "),
        "{message}"
    );
}

#[test]
fn what_is_not_understood_is_named_with_one_example_of_each_form() {
    for (text, part) in [
        ("every fortnight", "fortnight"),
        ("every monday at noonish", "noonish"),
        ("FREQ=WEEKLY;BYWEEKNO=3", "BYWEEKNO"),
        ("FREQ=SOMETIMES", "SOMETIMES"),
        ("0 9 * * 8", "8"),
        ("FREQ=DAILY;DTSTART=20270101", "DTSTART"),
    ] {
        let message = refused(text);
        assert!(message.contains(part), "{text}: {message}");
        assert!(message.contains("every weekday at 9"), "{text}: {message}");
        assert!(message.contains("0 9 * * 1-5"), "{text}: {message}");
        assert!(
            message.contains("FREQ=WEEKLY;BYDAY=MO;BYHOUR=9"),
            "{text}: {message}"
        );
    }
}

#[test]
fn an_unknown_zone_is_refused() {
    let message = match plan("every day", "Mars/Olympus", None, now()) {
        Err(Error::Invalid(message)) => message,
        other => panic!("expected a teaching error, got {:?}", other.map(|p| p.rule)),
    };

    assert!(message.contains("Europe/Madrid"), "{message}");
}

#[test]
fn a_local_time_that_does_not_exist_moves_forward_to_the_first_valid_instant() {
    // Madrid skips 02:00-03:00 on 28 March 2027.
    let plan = plan("every day at 2:30", TZ, None, local(2027, 3, 27, 12, 0)).unwrap();

    let next: Vec<i64> = plan
        .schedule
        .periods_from(local(2027, 3, 27, 12, 0))
        .take(2)
        .collect();

    assert_eq!(
        next,
        vec![local(2027, 3, 28, 3, 0), local(2027, 3, 29, 2, 30)]
    );
}

#[test]
fn an_ambiguous_local_time_takes_the_earlier_instant() {
    // Madrid repeats 02:00-03:00 on 31 October 2027: first at +02:00, then at +01:00.
    let plan = plan("every day at 2:30", TZ, None, local(2027, 10, 30, 12, 0)).unwrap();

    let next = plan
        .schedule
        .periods_from(local(2027, 10, 30, 12, 0))
        .next()
        .unwrap();

    let earlier: jiff::Timestamp = "2027-10-31T00:30:00Z".parse().unwrap();
    assert_eq!(next, earlier.as_millisecond());
}

#[test]
fn quarter_hours_across_the_spring_gap_never_repeat_an_instant() {
    let plan = plan("every 15 minutes", TZ, None, local(2027, 3, 28, 1, 40)).unwrap();

    let next: Vec<i64> = plan
        .schedule
        .periods_from(local(2027, 3, 28, 1, 40))
        .take(3)
        .collect();

    assert_eq!(
        next,
        vec![
            local(2027, 3, 28, 1, 45),
            local(2027, 3, 28, 3, 0),
            local(2027, 3, 28, 3, 15)
        ]
    );
}

#[test]
fn periods_from_a_moment_skip_the_ones_before_it() {
    let plan = plan("every day at 9", TZ, None, now()).unwrap();

    let first = plan.schedule.periods_from(local(2027, 6, 1, 9, 0)).next();

    assert_eq!(first, Some(local(2027, 6, 1, 9, 0)));
}

#[test]
fn a_counted_rule_ends() {
    let plan = plan("every week for 10 times", TZ, None, now()).unwrap();

    let all: Vec<i64> = plan.schedule.periods_from(now()).collect();

    assert_eq!(all.len(), 10);
    assert_eq!(all.last(), Some(&day(2027, 3, 1)));
    assert_eq!(plan.schedule.periods_from(day(2027, 3, 1) + 1).next(), None);
}

#[test]
fn the_day_of_a_period_is_its_calendar_day_in_the_zone() {
    let plan = plan("every day at 0:30", "America/New_York", None, now()).unwrap();

    let first = plan.schedule.periods_from(now()).next().unwrap();

    assert_eq!(plan.schedule.day(first), "2026-12-22");
}

/// The readers of repeats in words, on the web and the phone, write their rules for this parser.
#[test]
fn every_rule_the_readers_of_words_write_is_accepted() {
    let shared: serde_json::Value =
        serde_json::from_str(include_str!("../../android/parity/repeat-words.json")).unwrap();
    let rules: Vec<&str> = shared["cases"]
        .as_array()
        .unwrap()
        .iter()
        .filter_map(|case| case["rule"].as_str())
        .collect();
    assert!(!rules.is_empty());
    for text in rules {
        if let Err(e) = plan(text, TZ, None, now()) {
            panic!("{text}: {e:?}");
        }
    }
}
