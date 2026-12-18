//! The platform-free half of the people executor: how WhatsApp's answers become the same `WaUser` / `WaProfile`
//! shapes the gateway answers, so Kotlin and the planner (`rosty_app_core::people_sync`) cannot tell the two apart.

use std::collections::{BTreeMap, HashMap};

use rosty_wa_proto::{WaProfile, WaUser};

use crate::Error;
use crate::store::Names;

/// WhatsApp's rate-limit IQ code.
pub const RATE_LIMIT_CODE: u16 = 429;

/// One answer of `is_on_whatsapp`, reduced to what matters here.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Found {
    /// The phone JID (non-AD).
    pub jid: String,
    pub registered: bool,
    pub business: bool,
    pub verified_name: Option<String>,
}

/// One answer of `get_user_info`.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Info {
    pub about: Option<String>,
    pub picture_id: Option<String>,
    pub business: bool,
    pub verified_name: Option<String>,
    pub lid: Option<String>,
}

fn non_empty(text: Option<String>) -> Option<String> {
    text.map(|t| t.trim().to_owned()).filter(|t| !t.is_empty())
}

/// One `WaUser` per asked JID, in the asked order; a JID WhatsApp did not answer is not on WhatsApp.
pub fn lookup_answers(asked: &[String], found: Vec<Found>) -> Vec<WaUser> {
    let by_jid: HashMap<String, Found> = found.into_iter().map(|f| (f.jid.clone(), f)).collect();
    asked
        .iter()
        .map(|jid| match by_jid.get(jid) {
            Some(f) => WaUser {
                jid: jid.clone(),
                on_whatsapp: f.registered,
                business: f.business,
                verified_name: non_empty(f.verified_name.clone()),
            },
            None => WaUser {
                jid: jid.clone(),
                on_whatsapp: false,
                business: false,
                verified_name: None,
            },
        })
        .collect()
}

/// One `WaProfile` per asked JID. `fetched_ms` is set for every answered one (WhatsApp answered, even if with
/// nothing); a JID it left out keeps `fetched_ms: 0`, which the planner treats as unanswered.
pub fn profiles(
    asked: &[String],
    infos: &HashMap<String, Info>,
    names: &BTreeMap<String, Names>,
    now_ms: i64,
) -> Vec<WaProfile> {
    asked
        .iter()
        .map(|jid| {
            let known = names.get(jid);
            let mut profile = WaProfile {
                jid: jid.clone(),
                push_name: known.and_then(|n| non_empty(n.push_name.clone())),
                contact_name: known.and_then(|n| non_empty(n.contact_name.clone())),
                ..WaProfile::default()
            };
            if let Some(info) = infos.get(jid) {
                profile.about = non_empty(info.about.clone());
                profile.picture_id = non_empty(info.picture_id.clone());
                profile.business = info.business;
                profile.verified_name = non_empty(info.verified_name.clone());
                profile.lid = info.lid.clone();
                profile.fetched_ms = now_ms.max(1);
            }
            profile
        })
        .collect()
}

/// Maps an IQ failure: a 429 (or its text, should it arrive wrapped) is [`Error::RateLimited`].
pub fn classify(code: Option<u16>, backoff_s: Option<u32>, text: &str) -> Error {
    if code == Some(RATE_LIMIT_CODE) || text.contains("code=429") {
        return Error::RateLimited {
            retry_after_ms: backoff_s.map(|s| i64::from(s) * 1000),
        };
    }
    if text.contains("not connected") || text.contains("NotConnected") {
        return Error::NotConnected;
    }
    if text.contains("timed out") {
        return Error::Network(text.to_owned());
    }
    Error::Whatsapp(text.to_owned())
}

#[cfg(test)]
mod tests {
    use super::*;

    const A: &str = "100000000001@s.whatsapp.net";
    const B: &str = "100000000002@s.whatsapp.net";

    #[test]
    fn lookup_answers_every_asked_jid_in_order() {
        let asked = vec![A.to_owned(), B.to_owned()];
        let found = vec![Found {
            jid: B.into(),
            registered: true,
            business: true,
            verified_name: Some("  Shop ".into()),
        }];
        let users = lookup_answers(&asked, found);
        assert_eq!(users.len(), 2);
        assert_eq!(users[0].jid, A);
        assert!(!users[0].on_whatsapp);
        assert!(users[1].on_whatsapp && users[1].business);
        assert_eq!(users[1].verified_name.as_deref(), Some("Shop"));
    }

    #[test]
    fn profiles_merge_event_names_and_mark_answers() {
        let asked = vec![A.to_owned(), B.to_owned()];
        let mut infos = HashMap::new();
        infos.insert(
            A.to_owned(),
            Info {
                about: Some(String::new()),
                picture_id: Some("123".into()),
                ..Info::default()
            },
        );
        let mut names = BTreeMap::new();
        names.insert(
            A.to_owned(),
            Names {
                push_name: Some("Ada".into()),
                contact_name: Some(" ".into()),
            },
        );
        let out = profiles(&asked, &infos, &names, 5);
        assert_eq!(out[0].push_name.as_deref(), Some("Ada"));
        assert_eq!(out[0].contact_name, None);
        assert_eq!(out[0].about, None);
        assert_eq!(out[0].picture_id.as_deref(), Some("123"));
        assert_eq!(out[0].fetched_ms, 5);
        assert_eq!(out[1].fetched_ms, 0, "not answered");
    }

    #[test]
    fn classify_rate_limits() {
        assert!(matches!(
            classify(Some(429), Some(30), "x"),
            Error::RateLimited {
                retry_after_ms: Some(30_000)
            }
        ));
        assert!(matches!(
            classify(
                None,
                None,
                "received a server error response: code=429, text=''"
            ),
            Error::RateLimited {
                retry_after_ms: None
            }
        ));
        assert!(matches!(
            classify(None, None, "client is not connected"),
            Error::NotConnected
        ));
        assert!(matches!(
            classify(Some(500), None, "boom"),
            Error::Whatsapp(_)
        ));
    }
}
