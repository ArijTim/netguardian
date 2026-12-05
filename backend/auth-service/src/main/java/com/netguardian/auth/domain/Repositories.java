package com.netguardian.auth.domain;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public final class Repositories {

    private Repositories() {
    }

    public interface UserRepository extends JpaRepository<User, UUID> {

        @Query("select u from User u where lower(u.username) = lower(:username)")
        Optional<User> findByUsernameIgnoreCase(@Param("username") String username);

        @Query("select count(u) > 0 from User u where lower(u.username) = lower(:username)")
        boolean existsByUsernameIgnoreCase(@Param("username") String username);

        @Query("select count(u) > 0 from User u where lower(u.email) = lower(:email) and u.id <> :excludeId")
        boolean emailTakenByOther(@Param("email") String email, @Param("excludeId") UUID excludeId);

        @Query("""
                select u from User u where :q = ''
                  or lower(u.username) like lower(concat('%', :q, '%'))
                  or lower(u.fullName) like lower(concat('%', :q, '%'))
                  or lower(u.email) like lower(concat('%', :q, '%'))
                order by u.username""")
        List<User> search(@Param("q") String q);

        @Query("select count(u) > 0 from User u join u.roles r where r.name = 'ADMIN' and u.enabled = true")
        boolean anyEnabledAdmin();

        @Query("select distinct u from User u join u.roles r where u.enabled = true and r.name in :roles order by u.fullName")
        List<User> findEnabledWithAnyRole(@Param("roles") Collection<String> roles);
    }

    public interface RoleRepository extends JpaRepository<Role, Short> {
        List<Role> findByNameIn(Set<String> names);
    }
}
