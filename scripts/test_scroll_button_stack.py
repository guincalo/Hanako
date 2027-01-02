#!/usr/bin/env python3
"""Replay the actual ChatActivity scroll-button translations without an Android SDK."""
from pathlib import Path
import os
import re
import subprocess
import sys
import tempfile

default_source = Path(__file__).resolve().parents[1] / "TMessagesProj/src/main/java/org/telegram/ui/ChatActivity.java"
source = Path(sys.argv[1] if __name__ == "__main__" and len(sys.argv) > 1 else default_source).read_text()
start = source.index("    private void updatePagedownButtonsPosition()")
layout = source[start:source.index("\n    }", start) + len("\n    }")]
tile_height = re.search(r"addView\(mentiondownButton, LayoutHelper\.createFrame\(\d+, (\d+),", source)[1]
button_height = re.search(r"mentiondownButton\.addView\(mentiondownButtonImage, LayoutHelper\.createFrame\(\d+, (\d+),", source)[1]
circle_diameter = re.search(r"reactionsMentiondownButtonImage\.setOutlineProvider.*?outline\.setOval\(0, 0, AndroidUtilities\.dp\((\d+)\)", source, re.S)[1]
java = r"""
public class ScrollStack {
    static float density;
    static int checks, failures;
    static final int tileHeight = TILE_HEIGHT, buttonHeight = BUTTON_HEIGHT, circleDiameter = CIRCLE_DIAMETER;
    static int dp(float value) { return (int) Math.ceil(density * value); }
    static class View {
        static final int VISIBLE = 0;
        float y, badge;
        int getVisibility() { return VISIBLE; }
        float getTranslationY() { return y; }
        float getAnimatedTop() { return 7; }
        float getEnterProgress() { return badge; }
        void setTranslationY(float y) { this.y = y; }
    }
    View chatActivityEnterView = new View(), chatActivityEnterTopView = new View();
    View pagedownButton = new View(), pagedownButtonCounter = new View(), mentiondownButton = new View(),
         reactionsMentiondownButton = new View(), pollVotesMentiondownButton = new View();
    View searchUpButton, searchDownButton, suggestEmojiPanel;
    float pagedownButtonEnterProgress, searchUpDownEnterProgress, mentionsButtonEnterProgress,
          reactionsMentionButtonEnterProgress, pollVotesMentionButtonEnterProgress;
LAYOUT_METHOD
    void gap(float expected, float actual, String label) {
        checks++;
        if (Math.abs(expected - actual) > 0.001f) {
            if (++failures <= 5) System.out.printf("FAIL %s: expected %.2f got %.2f (density %.3f, pager %.2f/%s)%n",
                    label, expected, actual, density, pagedownButtonEnterProgress,
                    pagedownButtonCounter == null ? "missing" : pagedownButtonCounter.badge);
        }
    }
    void test() {
        for (float scale : new float[]{1f, 1.25f, 2.625f, 3.5f}) {
            density = scale;
            for (float pager : new float[]{1f, .75f, .5f, .25f, 0f}) {
                pagedownButtonEnterProgress = pager;
                for (float badge : new float[]{0f, .25f, .5f, .75f, 1f}) {
                    pagedownButtonCounter.badge = badge;
                    mentionsButtonEnterProgress = reactionsMentionButtonEnterProgress = pollVotesMentionButtonEnterProgress = 1f;
                    updatePagedownButtonsPosition();
                    float distance = mentiondownButton.y - reactionsMentiondownButton.y;
                    gap(dp(72), distance, "@ to heart");
                    gap(dp(72), reactionsMentiondownButton.y - pollVotesMentiondownButton.y, "heart to poll");
                    float overlap = Math.max(0, dp(tileHeight) - (dp(buttonHeight) - dp(circleDiameter)) / 2f - distance);
                    gap(0, overlap, "heart covers top of @ badge");
                    float firstAbovePager = mentiondownButton.y;
                    mentionsButtonEnterProgress = 0f;
                    updatePagedownButtonsPosition();
                    gap(firstAbovePager, reactionsMentiondownButton.y, "heart uses first slot when @ is absent");
                    reactionsMentionButtonEnterProgress = 0f;
                    updatePagedownButtonsPosition();
                    gap(firstAbovePager, pollVotesMentiondownButton.y, "poll uses first slot when lower buttons are absent");
                }
            }
        }
        System.out.printf("%d/%d scroll-stack checks passed%n", checks - failures, checks);
        if (failures != 0) System.exit(1);
    }
    public static void main(String[] args) { new ScrollStack().test(); }
}
""".replace("LAYOUT_METHOD", layout).replace("TILE_HEIGHT", tile_height).replace("BUTTON_HEIGHT", button_height).replace("CIRCLE_DIAMETER", circle_diameter)
with tempfile.TemporaryDirectory() as work:
    stub = Path(work) / "ScrollStack.java"
    stub.write_text(java)
    subprocess.run([os.environ.get("JAVA", "java"), str(stub)], check=True)
