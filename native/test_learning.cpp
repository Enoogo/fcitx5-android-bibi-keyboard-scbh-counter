// SPDX-License-Identifier: LGPL-2.1-or-later
#include "pendinglearning.h"
#include <cassert>

int main() {
    fcitx::PendingLearning editor, other;
    int frequency = 7, words = 0, restored = 0;
    auto use = [&] { ++frequency; };
    auto create = [&] { ++words; };
    editor.begin(2, use, [&] { ++restored; });
    other.begin(1, create);
    editor.erase();
    assert(frequency == 7 && restored == 0);
    editor.erase();
    editor.confirm();
    assert(frequency == 7 && restored == 1);
    other.confirm();
    assert(words == 1);
    editor.begin(3, create);
    editor.append(use);
    editor.erase(3);
    editor.confirm();
    assert(words == 1 && frequency == 7);
    editor.begin(2, use);
    editor.erase();
    editor.confirm();
    editor.confirm();
    assert(frequency == 8);
    editor.begin(1, use);
    editor.begin(1, create);
    editor.erase(5);
    assert(frequency == 9 && words == 1);
}
