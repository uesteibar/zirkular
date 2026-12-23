//! `UNUserNotificationCenter`. It works from a built `.app` alone.

use std::{
    sync::{mpsc, Mutex, PoisonError},
    time::Duration,
};

use block2::{DynBlock, RcBlock};
use objc2::{
    define_class, msg_send,
    rc::Retained,
    runtime::{Bool, NSObject, NSObjectProtocol, ProtocolObject},
    AllocAnyThread, DefinedClass,
};
use objc2_foundation::{
    NSActivityOptions, NSArray, NSBundle, NSError, NSProcessInfo, NSString, NSURL,
};
use objc2_user_notifications::{
    UNAuthorizationOptions, UNAuthorizationStatus, UNMutableNotificationContent, UNNotification,
    UNNotificationAttachment, UNNotificationDefaultActionIdentifier,
    UNNotificationPresentationOptions, UNNotificationRequest, UNNotificationResponse,
    UNNotificationSettings, UNNotificationSound, UNUserNotificationCenter,
    UNUserNotificationCenterDelegate,
};

use super::{
    center::{Desktop, Permission},
    message::Note,
    picture::Picture,
    Event,
};

const NOT_BUNDLED: &str =
    "Notifications need the built Zirkular app; this one was started without it.";
const NO_SETTINGS: &str = "macOS does not say whether Zirkular may show notifications.";
const ACTIVITY_REASON: &str = "Following what needs you";
const CALL_TIMEOUT: Duration = Duration::from_secs(5);
/// How long a call from the page waits for the person to answer the system.
const ASK_TIMEOUT: Duration = Duration::from_secs(30);

/// Why macOS refused to ask, as `requestAuthorization` reported it.
static REFUSED: Mutex<Option<String>> = Mutex::new(None);

/// `currentNotificationCenter` aborts the process outside an app bundle.
fn center() -> Option<Retained<UNUserNotificationCenter>> {
    let bundle = NSBundle::mainBundle();
    let bundled = bundle.bundlePath().to_string().ends_with(".app");
    (bundled && bundle.bundleIdentifier().is_some())
        .then(UNUserNotificationCenter::currentNotificationCenter)
}

/// Never from the main thread.
fn authorization(center: &UNUserNotificationCenter) -> Option<UNAuthorizationStatus> {
    let (sender, answer) = mpsc::channel();
    let block = RcBlock::new(move |settings: std::ptr::NonNull<UNNotificationSettings>| {
        // SAFETY: the system hands a live object for the length of the call.
        let settings = unsafe { settings.as_ref() };
        let _ = sender.send(settings.authorizationStatus());
    });
    center.getNotificationSettingsWithCompletionHandler(&block);
    answer.recv_timeout(CALL_TIMEOUT).ok()
}

/// Asks the person, once: macOS remembers the answer. Never from the main thread.
pub fn ask() {
    let Some(center) = center() else {
        return;
    };
    if authorization(&center) != Some(UNAuthorizationStatus::NotDetermined) {
        return;
    }
    let (sender, answer) = mpsc::channel();
    let block = RcBlock::new(move |_granted: Bool, error: *mut NSError| {
        // SAFETY: null, or a live object for the length of the call.
        let error = unsafe { error.as_ref() };
        *REFUSED.lock().unwrap_or_else(PoisonError::into_inner) =
            error.map(|e| e.localizedDescription().to_string());
        let _ = sender.send(());
    });
    center.requestAuthorizationWithOptions_completionHandler(
        UNAuthorizationOptions::Alert | UNAuthorizationOptions::Sound,
        &block,
    );
    let _ = answer.recv_timeout(ASK_TIMEOUT);
}

/// The file as macOS attaches it; it moves the file into its own store.
fn attachment(picture: &Picture) -> Option<Retained<UNNotificationAttachment>> {
    let path = NSString::from_str(picture.path().to_str()?);
    let url = NSURL::fileURLWithPath(&path);
    // SAFETY: no options, so there is no dictionary whose type could be wrong.
    unsafe {
        UNNotificationAttachment::attachmentWithIdentifier_URL_options_error(
            &NSString::from_str(""),
            &url,
            None,
        )
    }
    .map_err(|e| eprintln!("notifications: no picture: {}", e.localizedDescription()))
    .ok()
}

/// Puts `content` up. `Ok(Some(_))` is macOS saying no; `Err` is no answer, so
/// it may still show and must not be sent again.
fn add(
    center: &UNUserNotificationCenter,
    identifier: &str,
    content: &UNMutableNotificationContent,
) -> Result<Option<String>, String> {
    let request = UNNotificationRequest::requestWithIdentifier_content_trigger(
        &NSString::from_str(identifier),
        content,
        None,
    );
    let (sender, answer) = mpsc::channel();
    let block = RcBlock::new(move |error: *mut NSError| {
        // SAFETY: null, or a live object for the length of the call.
        let error = unsafe { error.as_ref() };
        let _ = sender.send(error.map(|e| e.localizedDescription().to_string()));
    });
    center.addNotificationRequest_withCompletionHandler(&request, Some(&block));
    answer
        .recv_timeout(CALL_TIMEOUT)
        .map_err(|e| format!("macOS did not answer: {e}"))
}

type Report = Box<dyn Fn(Event<String>) + Send + Sync>;

define_class!(
    // SAFETY: `NSObject` asks nothing of a subclass, and this one has no `Drop`.
    #[unsafe(super(NSObject))]
    #[name = "ZirkularNotificationDelegate"]
    #[ivars = Report]
    struct Delegate;

    unsafe impl NSObjectProtocol for Delegate {}

    unsafe impl UNUserNotificationCenterDelegate for Delegate {
        /// Without this nothing shows while the app is in front.
        #[unsafe(method(userNotificationCenter:willPresentNotification:withCompletionHandler:))]
        fn will_present(
            &self,
            _center: &UNUserNotificationCenter,
            notification: &UNNotification,
            completion: &DynBlock<dyn Fn(UNNotificationPresentationOptions)>,
        ) {
            let mut options =
                UNNotificationPresentationOptions::Banner | UNNotificationPresentationOptions::List;
            if notification.request().content().sound().is_some() {
                options |= UNNotificationPresentationOptions::Sound;
            }
            completion.call((options,));
        }

        #[unsafe(method(userNotificationCenter:didReceiveNotificationResponse:withCompletionHandler:))]
        fn did_receive(
            &self,
            _center: &UNUserNotificationCenter,
            response: &UNNotificationResponse,
            completion: &DynBlock<dyn Fn()>,
        ) {
            // SAFETY: a constant the framework defines.
            let click = unsafe { UNNotificationDefaultActionIdentifier };
            if *response.actionIdentifier() == *click {
                let id = response.notification().request().identifier().to_string();
                (self.ivars())(Event::Clicked { id, token: None });
            }
            completion.call(());
        }
    }
);

impl Delegate {
    fn new(report: Report) -> Retained<Self> {
        let this = Self::alloc().set_ivars(report);
        // SAFETY: `init` of `NSObject`.
        unsafe { msg_send![super(this), init] }
    }
}

struct Hooked {
    center: Retained<UNUserNotificationCenter>,
    /// The center holds its delegate weakly.
    _delegate: Retained<Delegate>,
}

pub struct UserNotifications {
    /// `None` outside an app bundle.
    hooked: Option<Hooked>,
    /// Keeps App Nap away while the app is open; the computer may still sleep.
    _activity: Retained<ProtocolObject<dyn NSObjectProtocol>>,
}

// SAFETY: `UNUserNotificationCenter` may be used from any thread, the delegate
// holds only a `Send + Sync` closure, and the activity token is only held.
unsafe impl Send for UserNotifications {}

impl UserNotifications {
    /// Hooks in before the app has finished launching.
    pub fn start(report: impl Fn(Event<String>) + Send + Sync + 'static) -> Self {
        let hooked = center().map(|center| {
            let delegate = Delegate::new(Box::new(report));
            center.setDelegate(Some(ProtocolObject::from_ref(&*delegate)));
            // What an earlier run left: nothing would take it down.
            center.removeAllPendingNotificationRequests();
            center.removeAllDeliveredNotifications();
            Hooked {
                center,
                _delegate: delegate,
            }
        });
        let _activity = NSProcessInfo::processInfo().beginActivityWithOptions_reason(
            NSActivityOptions::UserInitiatedAllowingIdleSystemSleep,
            &NSString::from_str(ACTIVITY_REASON),
        );
        Self { hooked, _activity }
    }

    fn center(&self) -> Result<&UNUserNotificationCenter, &'static str> {
        match &self.hooked {
            Some(hooked) => Ok(&hooked.center),
            None => Err(NOT_BUNDLED),
        }
    }
}

impl Desktop for UserNotifications {
    type Id = String;

    fn permission(&mut self) -> Permission {
        let center = match self.center() {
            Ok(center) => center,
            Err(reason) => return Permission::Unavailable(reason.into()),
        };
        match authorization(center) {
            None => Permission::Unavailable(NO_SETTINGS.into()),
            Some(UNAuthorizationStatus::Denied) => Permission::Blocked,
            Some(UNAuthorizationStatus::NotDetermined) => REFUSED
                .lock()
                .unwrap_or_else(PoisonError::into_inner)
                .as_ref()
                .map_or(Permission::NotAsked, |error| {
                    Permission::Unavailable(format!("macOS refused: {error}"))
                }),
            Some(_) => Permission::Granted,
        }
    }

    /// The same identifier replaces what is up.
    fn show(&mut self, note: &Note, _previous: Option<&String>) -> Result<String, String> {
        let center = self.center()?;
        let content = UNMutableNotificationContent::new();
        content.setTitle(&NSString::from_str(&note.title));
        content.setBody(&NSString::from_str(&note.body));
        if note.sound {
            content.setSound(Some(&UNNotificationSound::defaultSound()));
        }
        let identifier = note.key.identifier();
        // Without it the notification still shows: an error here costs the picture.
        if let Some(attachment) = note.picture.as_ref().and_then(attachment) {
            content.setAttachments(&NSArray::from_retained_slice(&[attachment]));
            match add(center, &identifier, &content)? {
                None => return Ok(identifier),
                // macOS said no, so nothing is up: once more, without it.
                Some(error) => eprintln!("notifications: not with its picture: {error}"),
            }
            content.setAttachments(&NSArray::new());
        }
        match add(center, &identifier, &content)? {
            None => Ok(identifier),
            Some(error) => Err(error),
        }
    }

    fn close(&mut self, id: &String) {
        let Ok(center) = self.center() else {
            return;
        };
        let ids = NSArray::from_retained_slice(&[NSString::from_str(id)]);
        center.removePendingNotificationRequestsWithIdentifiers(&ids);
        center.removeDeliveredNotificationsWithIdentifiers(&ids);
        // The removal is sent in the background. A round trip after it, so that
        // quitting does not overtake it.
        authorization(center);
    }
}
