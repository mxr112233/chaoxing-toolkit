package com.superstar.api.account.web;

import com.superstar.api.account.service.AccountService;
import com.superstar.api.account.dto.VerifyOutcome;
import com.superstar.api.account.dto.AccountView;
import com.superstar.api.account.dto.CourseView;
import com.superstar.api.account.dto.CreateAccountRequest;
import com.superstar.api.account.dto.UpdateAccountRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 账号相关接口 收参数、交给 AccountService、把结果原样返回。
 */
@RestController
@RequestMapping("/api/accounts")
public class AccountController {

    // 账号的全部业务规则都在它那儿。控制器只做三件事：收参数、转手、返回。
    private final AccountService accounts;

    public AccountController(AccountService accounts) {
        this.accounts = accounts;
    }

    /** 账号列表。永远不含密码——数据库里是明文，但接口这一层根本不带这个字段。 */
    @GetMapping
    public List<AccountView> list() {
        return accounts.list();
    }

    //新增账号
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AccountView create(@Valid @RequestBody CreateAccountRequest request) {
        return accounts.create(request.name(), request.username(), request.password());
    }

    /** 改账号。password 留空表示不改密码。 */
    @PutMapping("/{id}")
    public AccountView update(@PathVariable long id, @Valid @RequestBody UpdateAccountRequest request) {
        return accounts.update(id, request.name(), request.username(), request.password(), request.enabled());
    }

    /** 删账号，连带它的任务记录。有任务在跑时会返回 409。 */
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long id) {
        accounts.delete(id);
    }

    /** "测试登录"按钮：用库里存的凭证再试一次。 */
    @PostMapping("/{id}/login-check")
    public VerifyOutcome loginCheck(@PathVariable long id) {
        return accounts.verifyStored(id);
    }

    /** Reads the course list for one stored account. */
    @GetMapping("/{id}/courses")
    public List<CourseView> courses(@PathVariable long id) {
        return accounts.courses(id);
    }
}
