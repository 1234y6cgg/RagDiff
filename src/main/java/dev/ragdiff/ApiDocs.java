package dev.ragdiff;

import io.swagger.v3.oas.models.*;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.*;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import java.util.List;

@Configuration
class ApiDocs {
    @Bean OpenAPI ragDiffApi() {
        var schemas=new Components()
                .addSecuritySchemes("jwt",new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT"))
                .addSecuritySchemes("project",new SecurityScheme().type(SecurityScheme.Type.APIKEY)
                        .in(SecurityScheme.In.HEADER).name("X-Project-Id").description("登录后从 profile.projects 选择项目 id"));
        return new OpenAPI().components(schemas).info(new Info().title("RagDiff API").version("1.1.0")
                .description("团队模式先调用 POST /api/auth/login，在 Authorize 填入原始 token 和项目编号。单人模式仅供本机使用。"));
    }

    @Bean OperationCustomizer permissions(Accounts accounts) {
        return (op,h)->{
            if (!AccessWeb.business(h)) return op;
            String type=h.getBeanType().getSimpleName();
            String label=switch (type) {
                case "AccountController" -> "账号与项目";
                case "BatchController" -> "批量评测";
                case "HistoryController" -> "实验与费用";
                case "LabController" -> "RAG 实验室";
                case "DatasetController" -> "数据集";
                case "MonitorController" -> "质量监控";
                case "InsightController" -> "链路诊断";
                case "JudgeController" -> "模型裁判";
                default -> "离线评估";
            };
            op.setTags(List.of(label));
            String action=h.getMethod().getName();
            if (op.getSummary()==null) op.setSummary(label+" · "+switch(action) {
                case "demo" -> "运行本机演示"; case "config" -> "查看配置状态";
                case "dashboard" -> "计划和近期执行记录"; case "preview" -> "试跑门禁";
                case "list" -> "查询列表"; case "create" -> "创建"; case "toggle" -> "启用或暂停";
                case "run" -> "提交评测"; case "retry" -> "补跑失败批次"; case "cancel" -> "取消任务";
                case "status" -> "查看执行状态"; case "result" -> "读取实验快照";
                case "evaluate" -> "提交配对样本"; case "inspect" -> "诊断与问题簇";
                case "generate" -> "自动生成"; case "compare" -> "比较两个实验"; case "trend" -> "可比趋势";
                case "entry","detail" -> "查看详情"; case "edit","settings" -> "修改属性";
                case "examples" -> "创建模拟实验"; case "costs" -> "Token 用量与费用";
                case "versions" -> "版本列表"; case "publish" -> "发布审核结果"; case "restore" -> "还原草稿";
                case "snapshot" -> "题集快照"; case "suite" -> "导出批次题集"; case "createItem" -> "添加标注";
                case "editItem" -> "修改标注"; case "removeItem" -> "删除标注"; case "removeDocument" -> "删除文档";
                case "text","upload" -> "导入文档"; default -> action;
            });
            if (type.equals("BatchController") && List.of("run","retry","demo").contains(action)) {
                op.getResponses().remove("200");
                op.getResponses().addApiResponse("202",new ApiResponse().description("已接受，使用返回的 id 查询进度"));
                op.getResponses().addApiResponse("409",new ApiResponse().description("幂等键冲突或当前任务状态不允许提交"));
                if (action.equals("run")) op.addParametersItem(new io.swagger.v3.oas.models.parameters.HeaderParameter()
                        .name("Idempotency-Key").description("可选，项目内唯一").schema(new io.swagger.v3.oas.models.media.StringSchema()));
            }
            if (type.equals("EvaluationController")) {
                for (String key:List.of("save","example")) op.addParametersItem(new io.swagger.v3.oas.models.parameters.QueryParameter()
                        .name(key).description(key.equals("save")?"保存实验，需要写权限":"标记保存的实验为模拟数据")
                        .schema(new io.swagger.v3.oas.models.media.BooleanSchema()));
            }
            if (accounts.team() && !AccessWeb.open(h)) {
                var auth=new SecurityRequirement().addList("jwt");
                if (AccessWeb.project(h)) auth.addList("project");
                op.setSecurity(List.of(auth));
                op.getResponses().addApiResponse("401",new ApiResponse().description("未登录或令牌失效"))
                        .addApiResponse("403",new ApiResponse().description("非项目成员或角色权限不足"));
            }
            return op;
        };
    }
}
