package local.lab.sso;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.authority.mapping.GrantedAuthoritiesMapper;
import org.springframework.security.oauth2.client.oidc.web.logout.OidcClientInitiatedLogoutSuccessHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.core.oidc.user.OidcUserAuthority;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    static final String ADMIN_GROUP = "KC-Admins";

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http, ClientRegistrationRepository repo, Views views) throws Exception {
        // After the local logout, send the browser to Keycloak's end-session endpoint (id_token_hint + post_logout_redirect_uri).
        var oidcLogout = new OidcClientInitiatedLogoutSuccessHandler(repo);
        oidcLogout.setPostLogoutRedirectUri("{baseUrl}/");

        // PKCE (S256) for this confidential client as well.
        var resolver = new DefaultOAuth2AuthorizationRequestResolver(repo, "/oauth2/authorization");
        resolver.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());

        http.authorizeHttpRequests(a -> a
                .requestMatchers("/", "/login", "/login-error", "/error").permitAll()
                .requestMatchers("/admin", "/admin/**").hasAuthority("GROUP_" + ADMIN_GROUP)
                .anyRequest().authenticated())
            .oauth2Login(o -> o
                .loginPage("/login")                                   // our /login just forwards to Keycloak
                .failureUrl("/login-error")
                .authorizationEndpoint(e -> e.authorizationRequestResolver(resolver))
                .userInfoEndpoint(u -> u.userAuthoritiesMapper(groupsToAuthorities())))
            .exceptionHandling(e -> e.accessDeniedHandler(views::forbidden))
            .logout(l -> l.logoutSuccessHandler(oidcLogout))              // POST /logout (with CSRF token)
            .oidcLogout(l -> l.backChannel(Customizer.withDefaults()));   // POST /logout/connect/back-channel/keycloak
        // Spring Security changes the session id after login (session fixation protection) by default.
        return http.build();
    }

    /** Turns the ID token's "groups" claim into authorities GROUP_<name>. */
    @Bean
    GrantedAuthoritiesMapper groupsToAuthorities() {
        return authorities -> {
            Set<GrantedAuthority> out = new HashSet<>(authorities);
            for (GrantedAuthority a : authorities) {
                if (a instanceof OidcUserAuthority o) {
                    List<String> groups = o.getIdToken().getClaimAsStringList("groups");
                    if (groups != null) groups.forEach(g -> out.add(new SimpleGrantedAuthority("GROUP_" + g)));
                }
            }
            return out;
        };
    }
}
