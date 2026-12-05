package com.netguardian.device.domain;

import com.netguardian.device.domain.Entities.AuthorizedNetwork;
import com.netguardian.device.domain.Entities.DeviceCredential;
import com.netguardian.device.domain.Entities.DeviceInterface;
import com.netguardian.device.domain.Entities.DiscoveredHost;
import com.netguardian.device.domain.Entities.DiscoveryJob;
import com.netguardian.device.domain.Entities.NetworkDevice;
import com.netguardian.device.domain.Entities.NetworkLink;
import com.netguardian.device.domain.Entities.NetworkSegment;
import com.netguardian.device.domain.Entities.Site;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public final class Repositories {

    private Repositories() {
    }

    public interface SiteRepository extends JpaRepository<Site, UUID> {
        List<Site> findAllByOrderByName();
    }

    public interface SegmentRepository extends JpaRepository<NetworkSegment, UUID> {
        List<NetworkSegment> findAllByOrderByName();
    }

    public interface CredentialRepository extends JpaRepository<DeviceCredential, UUID> {
        List<DeviceCredential> findAllByOrderByName();
        boolean existsByNameIgnoreCase(String name);
    }

    public interface DeviceRepository extends JpaRepository<NetworkDevice, UUID>, JpaSpecificationExecutor<NetworkDevice> {
        @Query("select count(d) > 0 from NetworkDevice d where lower(d.name) = lower(:name) and d.id <> :excludeId")
        boolean nameTaken(@Param("name") String name, @Param("excludeId") UUID excludeId);

        @Query(value = "select count(*) > 0 from network_device where ip_address = cast(:ip as inet) and id <> :excludeId", nativeQuery = true)
        boolean ipTaken(@Param("ip") String ip, @Param("excludeId") UUID excludeId);

        @Query(value = "select * from network_device where ip_address = cast(:ip as inet)", nativeQuery = true)
        Optional<NetworkDevice> findByIp(@Param("ip") String ip);

        long countByCredentialId(UUID credentialId);

        List<NetworkDevice> findByMonitoringEnabledTrue();
    }

    public interface InterfaceRepository extends JpaRepository<DeviceInterface, UUID> {
        List<DeviceInterface> findByDeviceIdOrderByIfIndex(UUID deviceId);
        long countByDeviceId(UUID deviceId);
        Optional<DeviceInterface> findByDeviceIdAndIfIndex(UUID deviceId, int ifIndex);
        Optional<DeviceInterface> findByDeviceIdAndName(UUID deviceId, String name);
    }

    public interface LinkRepository extends JpaRepository<NetworkLink, UUID> {
        @Query("select l from NetworkLink l join fetch l.source join fetch l.target left join fetch l.sourceInterface left join fetch l.targetInterface")
        List<NetworkLink> findAllWithEndpoints();

        @Query("""
                select count(l) > 0 from NetworkLink l
                where ((l.source.id = :a and l.target.id = :b) or (l.source.id = :b and l.target.id = :a))""")
        boolean existsBetween(@Param("a") UUID a, @Param("b") UUID b);

        @Modifying
        @Query("delete from NetworkLink l where l.source.id = :id or l.target.id = :id")
        int deleteByDevice(@Param("id") UUID deviceId);
    }

    public interface AuthorizedNetworkRepository extends JpaRepository<AuthorizedNetwork, UUID> {
        List<AuthorizedNetwork> findAllByOrderByCidr();

        @Query(value = "select count(*) > 0 from authorized_network where cidr = cast(:cidr as cidr)", nativeQuery = true)
        boolean existsCidr(@Param("cidr") String cidr);

        /** The approved range that fully contains the requested one (PostgreSQL <<= operator). */
        @Query(value = "select * from authorized_network where cast(:cidr as cidr) <<= cidr order by masklen(cidr) desc limit 1", nativeQuery = true)
        Optional<AuthorizedNetwork> findContaining(@Param("cidr") String cidr);
    }

    public interface DiscoveryJobRepository extends JpaRepository<DiscoveryJob, UUID> {
        List<DiscoveryJob> findTop20ByOrderByCreatedAtDesc();
        boolean existsByStatusIn(List<Entities.DiscoveryStatus> statuses);
    }

    public interface DiscoveredHostRepository extends JpaRepository<DiscoveredHost, UUID> {
        @Query(value = "select * from discovered_host where job_id = :jobId order by ip_address", nativeQuery = true)
        List<DiscoveredHost> findByJobOrdered(@Param("jobId") UUID jobId);

        @Query(value = "select * from discovered_host where job_id = :jobId and ip_address = cast(:ip as inet)", nativeQuery = true)
        Optional<DiscoveredHost> findByJobAndIp(@Param("jobId") UUID jobId, @Param("ip") String ip);
    }
}
