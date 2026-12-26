#include "native_refresh_requests.h"

#include <cstdlib>
#include <iostream>

namespace {
void expect(bool value, const char* message) {
    if (!value) { std::cerr << message << '\n'; std::exit(1); }
}
}

int main() {
    hookit::NativeRefreshRequests requests;
    expect(!requests.pending(), "no work before notification");
    requests.request();
    const auto first = requests.snapshot();
    expect(requests.pending(), "a skipped callback retains work");
    requests.request();
    requests.complete(first);
    expect(requests.pending(), "a notification during scanning cannot be acknowledged by the older scan");
    const auto second = requests.snapshot();
    requests.complete(second);
    expect(!requests.pending(), "complete rescan acknowledges the observed generation");
    requests.request();
    expect(requests.pending(), "later loads restart the pending state");
    // A failed scan intentionally makes no complete() call.
    const auto failed = requests.snapshot();
    requests.complete(failed, false);
    expect(requests.pending() && failed == requests.snapshot(), "failed scan does not clear notification");
    requests.complete(requests.snapshot());
    expect(!requests.pending(), "subsequent successful scan recovers");
}
