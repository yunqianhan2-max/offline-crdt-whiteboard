package cn.edu.btbu.whiteboard.ui;

import android.graphics.PointF;
import android.graphics.RectF;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import cn.edu.btbu.whiteboard.core.ObjectProperty;
import cn.edu.btbu.whiteboard.core.ObjectType;
import cn.edu.btbu.whiteboard.data.FreeBoardRepository.Edit;

final class BoardTemplates {
    static final String[] NAMES = {"头脑风暴", "思维导图", "任务看板", "系统架构图", "学习计划", "项目规划"};
    static final String[] DESCRIPTIONS = {
            "收集想法，整理下一步", "从一个主题展开", "跟踪待办、进行中和完成",
            "梳理模块与数据流", "安排本周的学习任务", "按阶段拆解交付"
    };

    static List<Edit> create(int template) {
        List<Edit> items = new ArrayList<>();
        String[] headers;
        String[] examples;
        switch (template) {
            case 0:
                headers = new String[]{"想法", "待验证", "下一步"};
                examples = new String[]{"写下一个新想法", "我们还需要了解什么？", "选出要尝试的一项"};
                break;
            case 1:
                nodes(items, "中心主题", new String[]{"分支一", "分支二", "分支三"});
                return items;
            case 2:
                headers = new String[]{"待办", "进行中", "已完成"};
                examples = new String[]{"收集需求", "原型设计", "项目初始化"};
                break;
            case 3:
                nodes(items, "系统入口", new String[]{"客户端", "业务服务", "数据存储"});
                return items;
            case 4:
                headers = new String[]{"目标", "学习安排", "复习"};
                examples = new String[]{"本周要掌握的内容", "为关键任务留出时间", "记录错题和疑问"};
                break;
            case 5:
                headers = new String[]{"启动", "实施", "交付"};
                examples = new String[]{"确认范围与负责人", "跟踪里程碑", "安排走查和验收"};
                break;
            default: return items;
        }
        label(items, -300, -140, 450, NAMES[template], 34);
        for (int i = 0; i < headers.length; i++) {
            int x = -300 + i * 205;
            label(items, x, -56, 184, headers[i], 24);
            note(items, x, 0, examples[i], i);
        }
        return items;
    }

    private static void nodes(List<Edit> items, String center, String[] branches) {
        for (int i = 0; i < branches.length; i++) {
            int x = -205 + i * 205;
            RectF rect = new RectF(Math.min(0, x), -12, Math.max(0, x) + 1, 106);
            Map<ObjectProperty<?>, Object> values = ObjectScene.values(rect, ObjectScene.PURPLE,
                    ObjectScene.INK, "", 20, 3);
            values.put(ObjectProperty.PATH, ObjectScene.encodePath(
                    Arrays.asList(new PointF(0, -12), new PointF(x, 105)), rect, ObjectType.ELBOW));
            items.add(Edit.create(ObjectType.ELBOW, values));
        }
        note(items, -88, -132, center, 2);
        for (int i = 0; i < branches.length; i++) note(items, -293 + i * 205, 102, branches[i], i);
    }

    private static void label(List<Edit> items, int x, int y, int width, String title, float size) {
        items.add(Edit.create(ObjectType.TEXT, ObjectScene.values(new RectF(x, y, x + width, y + 60),
                0, ObjectScene.INK, title, size, 3)));
    }

    private static void note(List<Edit> items, int x, int y, String title, int color) {
        items.add(Edit.create(ObjectType.STICKY_NOTE, ObjectScene.values(new RectF(x, y, x + 176, y + 120),
                ObjectScene.COLORS[color], ObjectScene.INK, title, 21, 3)));
    }
}
