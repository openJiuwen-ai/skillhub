package com.openjiuwen.iam.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.openjiuwen.common.data.entity.Users;
import com.openjiuwen.common.data.mapper.UsersMapper;
import com.openjiuwen.common.data.service.UsersService;
import org.springframework.stereotype.Service;

/**
 * 站内用户主表；一个第三方账号一行，GitCode/GitHub/AgentOS 互不合并；无头像列，头像由前端取名称首字符生成 服务实现。
 */
@Service
public class UsersServiceImpl extends ServiceImpl<UsersMapper, Users> implements UsersService {
}
