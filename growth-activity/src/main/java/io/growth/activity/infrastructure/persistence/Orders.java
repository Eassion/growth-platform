package io.growth.activity.infrastructure.persistence;

import io.growth.activity.domain.DrawTemplate.Order;

import org.apache.ibatis.annotations.*;

@Mapper
public interface Orders {
    @Select(
            """
            select id, pool_id, candidate, completed_before, day_draw_no, result_id from draw_order_SUFFIX
            where user_id=#{user} and activity_id=#{activity} and request_id=#{request}
            """)
    Order find(String user, long activity, String request);

    @Insert(
            """
insert into draw_order_SUFFIX
(id,user_id,activity_id,request_id,pool_id,candidate,completed_before,day_draw_no,created_at)
values(#{order.id},#{user},#{activity},#{request},#{order.pool},#{order.candidate},#{order.completed},#{order.dayDrawNo},#{now})
""")
    void insert(Order order, String user, long activity, String request, long now);

    @Update("update draw_order_SUFFIX set result_id=#{prize} where id=#{id} and result_id is null")
    int complete(String id, long prize);
}
