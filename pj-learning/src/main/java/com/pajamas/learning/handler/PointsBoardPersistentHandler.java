package com.pajamas.learning.handler;


import com.pajamas.common.utils.CollUtils;
import com.pajamas.common.utils.DateUtils;
import com.pajamas.learning.constants.RedisConstants;
import com.pajamas.learning.domain.po.PointsBoard;
import com.pajamas.learning.service.IPointsBoardSeasonService;
import com.pajamas.learning.service.IPointsBoardService;
import com.pajamas.learning.utils.TableInfoContext;
import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

@Component
@RequiredArgsConstructor
public class PointsBoardPersistentHandler {

    private final IPointsBoardSeasonService seasonService;

    private final IPointsBoardService pointsBoardService;

    private final StringRedisTemplate redisTemplate;

    @XxlJob("createTableJob")
    public void createPointsBoardTableOfLastSeason(){
        // 1.获取上月时间
        LocalDateTime time = LocalDateTime.now().minusMonths(1);
        // 2.查询赛季id
        Integer season = seasonService.querySeasonByTime(time);
        if (season == null) {
            // 赛季不存在
            return;
        }
        // 3.创建表
        pointsBoardService.createPointsBoardTableBySeason(season);
    }

    @XxlJob("savePointsBoard2DB")
    public void savePointsBoard2DB(){
        // 1. 获取上月时间
        LocalDateTime time = LocalDateTime.now().minusMonths(1);

        // 2. 计算动态表名
        // 2.1. 查询赛季信息
        Integer season = seasonService.querySeasonByTime(time);
        // 2.2. 存入ThreadLocal
        TableInfoContext.setInfo("points_board_" + season);

        // 3. 查询榜单数据
        // 3.1. 拼接KEY
        String key = RedisConstants.POINTS_RECORD_KEY_PREFIX + time.format(DateUtils.POINTS_DATE_SUFFIX_FORMATTER);
        // 3.2. 查询数据
        int index = XxlJobHelper.getShardIndex();
        int total = XxlJobHelper.getShardTotal();
        int pageNo = index + 1;
        int pageSize = 1000;//测试用10
        while (true) {
            List<PointsBoard> boardList = pointsBoardService.queryCurrentBoardList(key, pageNo, pageSize);
            if (CollUtils.isEmpty(boardList)) {
                break;
            }
            // 4. 持久化到数据库
            // 4.1. 把排名信息写入id
            boardList.forEach(b -> {
                b.setId(b.getRank().longValue());
                b.setRank(null);
            });
            // 4.2. 持久化
            pointsBoardService.saveBatch(boardList);
            // 5. 翻页
            pageNo+=total;
        }
        TableInfoContext.remove();
    }
    @XxlJob("clearPointsBoardFromRedis")
    public void clearPointsBoardFromRedis(){
        // 1.获取上月时间
        LocalDateTime time = LocalDateTime.now().minusMonths(1);
        // 2.计算key
        String key = RedisConstants.POINTS_RECORD_KEY_PREFIX + time.format(DateUtils.POINTS_DATE_SUFFIX_FORMATTER);
        // 3.删除
        redisTemplate.unlink(key);
    }
}