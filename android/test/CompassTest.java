package com.jamlee.ds4ipad;

import com.jamlee.ds4ipad.core.Compass;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 回显方向表的回归用例：屏幕坐标 y 向下为正，上推是负值。
 * 前提：摇杆值已由 Stick8 归一化到 ±1。
 * 期望：上推读北、下推读南，右上读东北——早先这里整表反了一次。
 * 失败会怎样：映射页的「方向」把上下说反，用户照着调反而调错。
 */
@DisplayName("八向读数")
@Epic("单元 · 纯计算（small）")
@Feature("摇杆")
class CompassTest {

    @Test
    @DisplayName("上推读北、下推读南")
    @Description("前提：摇杆推满上下。期望：-1 是北(6)、+1 是南(2)。失败会怎样：整表上下颠倒，用户照着调反。")
    void upAndDownNotSwapped() {
        assertEquals(6, Compass.sector(0f, -1f), "上推应为北");
        assertEquals(2, Compass.sector(0f, 1f), "下推应为南");
    }

    @Test
    @DisplayName("右上读东北、右下读东南")
    @Description("前提：45° 斜推。期望：右上 7、右下 1。失败会怎样：斜向读成相邻的直向，搓招起手就不对。")
    void diagonalsFollowTheScreen() {
        assertEquals(7, Compass.sector(1f, -1f), "右上应为东北");
        assertEquals(1, Compass.sector(1f, 1f), "右下应为东南");
    }

    @Test
    @DisplayName("左下读西南、左上读西北")
    @Description("前提：左半边两个斜角。期望：左下 3、左上 5，四个斜角各落一格。失败会怎样：左半边斜向读反，映射页文字与实际方向不符。")
    void leftDiagonals() {
        assertEquals(3, Compass.sector(-1f, 1f), "左下应为西南");
        assertEquals(5, Compass.sector(-1f, -1f), "左上应为西北");
    }

    @Test
    @DisplayName("正左右不动")
    @Description("前提：纯横推。期望：右 0(东)、左 4(西)。失败会怎样：左右两格错位，整张表跟着错。")
    void sidesStayPut() {
        assertEquals(0, Compass.sector(1f, 0f), "右推应为东");
        assertEquals(4, Compass.sector(-1f, 0f), "左推应为西");
    }

    @Test
    @DisplayName("刚好偏上一点仍读东，不越界成第 8 格")
    @Description("前提：x=1、y=-0.001，角度 359.9°，按角度除 45 会得到 8。期望：模回 0(东)。"
            + "失败会怎样：索引 8 越出八向表，映射页取方向名时越界或读成空白。")
    void wrapAroundStaysInRange() {
        int s = Compass.sector(1f, -0.001f);
        assertEquals(0, s, "359.9° 应模回东(0)");
        assertTrue(s >= 0 && s < Compass.N, "读数必须落在 0..7，实际 " + s);
    }

    @Test
    @DisplayName("22.5° 分界：0.41 读东，0.42 读东南")
    @Description("前提：横轴上偏一点点。期望：22.3° 仍算东，22.8° 进东南。"
            + "失败会怎样：分界挪了以后斜推与直推的边界跟着挪，格斗游戏里的斜向起手会丢。")
    void diagonalThreshold() {
        assertEquals(0, Compass.sector(1f, 0.41f), "22.3° 仍应是东");
        assertEquals(1, Compass.sector(1f, 0.42f), "22.8° 应进东南");
    }
}