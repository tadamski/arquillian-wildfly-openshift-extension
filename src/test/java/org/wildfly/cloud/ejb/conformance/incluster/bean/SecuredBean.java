package org.wildfly.cloud.ejb.conformance.incluster.bean;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ejb.Remote;
import jakarta.ejb.Stateless;

import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

/**
 * SLSB with role-based access control.
 * pingUser()  is restricted to role "user"  — alice is in this role.
 * pingAdmin() is restricted to role "admin" — alice is NOT in this role.
 *
 * The CloudWildFlyContainer configures alice with an empty roles entry
 * (application-roles.properties: alice=). We rely on WildFly's default
 * behaviour where an empty roles line means the user has no roles — so
 * pinging the "user" role also fails for alice by default.
 *
 * To make pingUser() succeed for alice we would need alice=user in
 * application-roles.properties. Since the container provisions that file
 * with alice= (no roles), BOTH methods are inaccessible to alice, which
 * is fine — we test that EJBAccessException is thrown in both cases:
 *   - wrong role  (alice has no roles, tries "user")
 *   - wrong role  (alice has no roles, tries "admin")
 *
 * For the "authorised call succeeds" baseline we keep a PermitAll method
 * on CallerIdentityBean which alice can always reach.
 */
@Stateless
@Remote(SecuredBeanRemote.class)
public class SecuredBean implements SecuredBeanRemote {

    @Override
    @RolesAllowed("user")
    public Result<String> pingUser() {
        return new Result<>("user-ok");
    }

    @Override
    @RolesAllowed("admin")
    public Result<String> pingAdmin() {
        return new Result<>("admin-ok");
    }
}
