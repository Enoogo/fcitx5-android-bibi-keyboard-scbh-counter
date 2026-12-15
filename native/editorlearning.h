// SPDX-License-Identifier: LGPL-2.1-or-later
#pragma once
#include "pendinglearning.h"
#include <fcitx/inputcontext.h>
#include <fcitx/inputcontextproperty.h>

namespace fcitx {
struct EditorLearning final : InputContextProperty, PendingLearning {
    static constexpr auto name = "androidPendingLearning";
    static EditorLearning *get(InputContext *ic) {
        return ic ? ic->propertyAs<EditorLearning>(name) : nullptr;
    }
};
} // namespace fcitx
