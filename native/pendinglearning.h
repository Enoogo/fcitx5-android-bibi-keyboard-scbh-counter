// SPDX-License-Identifier: LGPL-2.1-or-later
#pragma once
#include <cstddef>
#include <functional>
#include <utility>

namespace fcitx {
// A single editor owns one unconfirmed commit. No timers, dictionary snapshots
// or "forget word" calls: discarding this action leaves prior usage intact.
class PendingLearning {
public:
    using Action = std::function<void()>;

    void begin(size_t length, Action learn, Action undoContext = {}) {
        confirm();
        remaining_ = length;
        learn_ = std::move(learn);
        undo_ = std::move(undoContext);
        if (!length) confirm();
    }

    void append(Action action) {
        if (!remaining_) {
            if (action) action();
            return;
        }
        auto previous = std::move(learn_);
        learn_ = [previous = std::move(previous), action = std::move(action)] {
            if (previous) previous();
            if (action) action();
        };
    }

    void confirm() { finish(true); }

    void erase(size_t count = 1) {
        if (!remaining_) return;
        if (count >= remaining_) finish(false);
        else remaining_ -= count;
    }

private:
    void finish(bool keep) {
        auto action = std::move(keep ? learn_ : undo_);
        remaining_ = 0;
        learn_ = undo_ = nullptr;
        if (action) action();
    }

    size_t remaining_ = 0; // Unicode code points, not UTF-8 bytes
    Action learn_, undo_;
};
} // namespace fcitx
