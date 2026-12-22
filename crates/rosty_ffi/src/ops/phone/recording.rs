//! `call_recording.*`: names, limits and matching of recorded calls. Stateless: the platform owns the files.

use super::NOW;
use crate::envelope::FfiError;
use crate::op;
use crate::ops::registry::{Case, OpSpec};
use rosty_core::call_recording::{self, CallSpan, Limits, Plan, Recording};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};

pub(super) const OPS: &[OpSpec] = &[
    op!("call_recording.name", NameReq, NameAns, name, name_cases),
    op!("call_recording.plan", PlanReq, Plan, plan, plan_cases),
    op!(
        "call_recording.for_calls",
        ForCallsReq,
        ForCallsAns,
        for_calls,
        for_calls_cases
    ),
];

#[derive(Deserialize)]
struct NameReq {
    started_ms: i64,
    tz_offset_s: i32,
    incoming: bool,
    /// Names already on the phone.
    #[serde(default)]
    taken: Vec<String>,
}

#[derive(Serialize)]
struct NameAns {
    name: String,
}

fn name(req: NameReq) -> Result<NameAns, FfiError> {
    Ok(NameAns {
        name: call_recording::file_name(req.started_ms, req.tz_offset_s, req.incoming, &req.taken),
    })
}

fn name_cases() -> Vec<Case> {
    vec![
        Case::new(json!({"started_ms": NOW, "tz_offset_s": 10800, "incoming": true})),
        Case::named(
            "taken",
            json!({"started_ms": NOW, "tz_offset_s": 10800, "incoming": false,
                   "taken": ["call-20260921-171320-out", "call-20260921-161320-out"]}),
        ),
    ]
}

#[derive(Deserialize)]
struct PlanReq {
    recordings: Vec<Recording>,
    limits: Limits,
    now_ms: i64,
    /// The recording that was just saved: never deleted for its size.
    #[serde(default)]
    saved: Option<String>,
}

fn plan(req: PlanReq) -> Result<Plan, FfiError> {
    Ok(call_recording::plan(
        &req.recordings,
        req.limits,
        req.now_ms,
        req.saved.as_deref(),
    ))
}

fn sample() -> Value {
    json!([
        {"name": "call-20260921-171320-in", "number": "+905321234567", "call_ms": NOW, "size_bytes": 400_000},
        {"name": "call-20260921-161320-out", "number": "+902125550102", "call_ms": NOW - 3_600_000,
         "size_bytes": 300_000},
        {"name": "call-20260811-171320-in", "call_ms": NOW - 3_542_400_000_i64, "size_bytes": 100_000}
    ])
}

fn plan_cases() -> Vec<Case> {
    vec![
        Case::new(json!({"recordings": sample(), "limits": {}, "now_ms": NOW})),
        Case::named(
            "limits",
            json!({"recordings": sample(), "limits": {"keep_days": 30, "max_bytes": 500_000}, "now_ms": NOW,
                   "saved": "call-20260921-171320-in"}),
        ),
    ]
}

#[derive(Deserialize)]
struct ForCallsReq {
    recordings: Vec<Recording>,
    calls: Vec<CallSpan>,
}

#[derive(Serialize)]
struct ForCallsAns {
    /// One list of recording names per call, oldest first.
    names: Vec<Vec<String>>,
}

fn for_calls(req: ForCallsReq) -> Result<ForCallsAns, FfiError> {
    Ok(ForCallsAns {
        names: call_recording::for_calls(&req.recordings, &req.calls),
    })
}

fn for_calls_cases() -> Vec<Case> {
    vec![Case::new(json!({"recordings": sample(), "calls": [
        {"number": "0532 123 45 67", "first_ms": NOW - 90_000, "last_ms": NOW},
        {"number": "+902125550102", "first_ms": NOW, "last_ms": NOW}
    ]}))]
}
