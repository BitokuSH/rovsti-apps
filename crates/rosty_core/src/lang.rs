//! The language of the sentences this crate writes for people.
//!
//! The app tells the core its language once ([`set`], through the `core.set_language` op) and again when the user
//! changes it; every sentence, date and label is then written in it. The default is English, so tests and logs read
//! the same on every machine. A test that wants Turkish wraps its calls in [`with`].
//!
//! Turkish sentences are built so that no suffix has to follow a name the user typed ("Şu kişiye iletildi: Ayşe",
//! never "Ayşe'ye iletildi"), and a noun after a number stays singular ("3 kişi").
//!
//! Only words a person reads go through here. Tokens that are stored, parsed or sent (vCard types, CSV column names,
//! JSON values, wire kinds) stay as they are in every language.

use std::cell::Cell;
use std::sync::atomic::{AtomicBool, Ordering};

/// A language the texts exist in. Anything unknown reads as English.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Hash)]
pub enum Lang {
    #[default]
    En,
    Tr,
}

impl Lang {
    /// From a locale tag as phones write it: `tr`, `tr-TR`, `tr_TR`, `TR`. Unknown tags are English.
    pub fn from_tag(tag: &str) -> Self {
        let language = tag.trim().split(['-', '_']).next().unwrap_or_default();
        if language.eq_ignore_ascii_case("tr") || language.eq_ignore_ascii_case("tur") {
            Self::Tr
        } else {
            Self::En
        }
    }

    /// The two-letter tag.
    pub fn tag(self) -> &'static str {
        match self {
            Self::En => "en",
            Self::Tr => "tr",
        }
    }
}

static TURKISH: AtomicBool = AtomicBool::new(false);

thread_local! {
    static OVERRIDE: Cell<Option<Lang>> = const { Cell::new(None) };
}

/// Sets the language of the whole process.
pub fn set(lang: Lang) {
    TURKISH.store(lang == Lang::Tr, Ordering::Relaxed);
}

/// The language sentences are written in now.
pub fn current() -> Lang {
    OVERRIDE.get().unwrap_or_else(|| {
        if TURKISH.load(Ordering::Relaxed) {
            Lang::Tr
        } else {
            Lang::En
        }
    })
}

/// Runs `f` with `lang` on this thread only, so parallel tests do not disturb each other.
pub fn with<T>(lang: Lang, f: impl FnOnce() -> T) -> T {
    struct Restore(Option<Lang>);
    impl Drop for Restore {
        fn drop(&mut self) {
            OVERRIDE.set(self.0);
        }
    }
    let _restore = Restore(OVERRIDE.replace(Some(lang)));
    f()
}

/// The text of the current language.
pub fn pick<T>(en: T, tr: T) -> T {
    match current() {
        Lang::En => en,
        Lang::Tr => tr,
    }
}

/// `format!` in the current language: `say!("{n} contacts", "{n} kişi")`. Arguments follow both literals and are
/// shared by them: `say!("Call {}", "Ara: {}", name)`.
#[macro_export]
macro_rules! say {
    ($en:literal, $tr:literal $(, $($arg:tt)*)?) => {
        match $crate::lang::current() {
            $crate::lang::Lang::En => ::std::format!($en $(, $($arg)*)?),
            $crate::lang::Lang::Tr => ::std::format!($tr $(, $($arg)*)?),
        }
    };
}

/// Full month name for 1..=12 (clamped): "September" / "Eylül".
pub fn month_name(month: u32) -> &'static str {
    const EN: [&str; 12] = [
        "January",
        "February",
        "March",
        "April",
        "May",
        "June",
        "July",
        "August",
        "September",
        "October",
        "November",
        "December",
    ];
    const TR: [&str; 12] = [
        "Ocak", "Şubat", "Mart", "Nisan", "Mayıs", "Haziran", "Temmuz", "Ağustos", "Eylül", "Ekim",
        "Kasım", "Aralık",
    ];
    pick(EN, TR)[month.clamp(1, 12) as usize - 1]
}

/// Short month name for 1..=12 (clamped): "Sep" / "Eyl".
pub fn month_short(month: u32) -> &'static str {
    const EN: [&str; 12] = [
        "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
    ];
    const TR: [&str; 12] = [
        "Oca", "Şub", "Mar", "Nis", "May", "Haz", "Tem", "Ağu", "Eyl", "Eki", "Kas", "Ara",
    ];
    pick(EN, TR)[month.clamp(1, 12) as usize - 1]
}

/// Full weekday name, 0 = Sunday (taken modulo 7): "Saturday" / "Cumartesi".
pub fn weekday_name(from_sunday: u32) -> &'static str {
    const EN: [&str; 7] = [
        "Sunday",
        "Monday",
        "Tuesday",
        "Wednesday",
        "Thursday",
        "Friday",
        "Saturday",
    ];
    const TR: [&str; 7] = [
        "Pazar",
        "Pazartesi",
        "Salı",
        "Çarşamba",
        "Perşembe",
        "Cuma",
        "Cumartesi",
    ];
    pick(EN, TR)[from_sunday as usize % 7]
}

/// Short weekday name, 0 = Sunday (taken modulo 7): "Sat" / "Cmt".
pub fn weekday_short(from_sunday: u32) -> &'static str {
    const EN: [&str; 7] = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"];
    const TR: [&str; 7] = ["Paz", "Pzt", "Sal", "Çar", "Per", "Cum", "Cmt"];
    pick(EN, TR)[from_sunday as usize % 7]
}

/// `value` with one decimal and this language's decimal mark: "1.2" / "1,2".
pub fn one_decimal(value: f64) -> String {
    let text = format!("{value:.1}");
    match current() {
        Lang::En => text,
        Lang::Tr => text.replace('.', ","),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tags_as_phones_write_them() {
        for tag in ["tr", "tr-TR", "tr_TR", "TR", " tr ", "tur"] {
            assert_eq!(Lang::from_tag(tag), Lang::Tr, "{tag:?}");
        }
        for tag in ["", "en", "en-US", "de-DE", "trx"] {
            assert_eq!(Lang::from_tag(tag), Lang::En, "{tag:?}");
        }
    }

    #[test]
    fn with_is_scoped_to_the_call_and_the_thread() {
        let n = 3;
        assert_eq!(say!("{n} contacts", "{n} kişi"), "3 contacts");
        with(Lang::Tr, || {
            assert_eq!(say!("{n} contacts", "{n} kişi"), "3 kişi");
            assert_eq!(say!("Call {}", "Ara: {}", "Ayşe"), "Ara: Ayşe");
            assert_eq!(
                std::thread::spawn(current).join().expect("no panic"),
                Lang::En
            );
            with(Lang::En, || assert_eq!(pick("a", "b"), "a"));
            assert_eq!(pick("a", "b"), "b");
        });
        assert_eq!(current(), Lang::En);
    }

    #[test]
    fn calendar_words() {
        assert_eq!((month_name(9), month_short(9)), ("September", "Sep"));
        assert_eq!((weekday_name(6), weekday_short(6)), ("Saturday", "Sat"));
        with(Lang::Tr, || {
            assert_eq!((month_name(9), month_short(9)), ("Eylül", "Eyl"));
            assert_eq!((weekday_name(6), weekday_short(6)), ("Cumartesi", "Cmt"));
            assert_eq!(one_decimal(1.25), "1,2");
        });
    }
}
