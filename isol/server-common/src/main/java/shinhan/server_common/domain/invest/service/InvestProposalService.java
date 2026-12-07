package shinhan.server_common.domain.invest.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import shinhan.server_common.domain.invest.dto.InvestProposalDetailResponse;
import shinhan.server_common.domain.invest.entity.InvestProposal;
import shinhan.server_common.domain.invest.entity.InvestProposalResponse;
import shinhan.server_common.domain.invest.repository.InvestProposalResponseRepository;
import shinhan.server_common.domain.stock.repository.CorpCodeRepository;

@Service
@Transactional
public class InvestProposalService {

    CorpCodeRepository corpCodeRepository;
    InvestProposalResponseRepository investProposalResponseRepository;
    @Autowired
    InvestProposalService(CorpCodeRepository corpCodeRepository
    ,InvestProposalResponseRepository investProposalResponseRepository){
        this.corpCodeRepository = corpCodeRepository;
        this.investProposalResponseRepository = investProposalResponseRepository;
    }

    public InvestProposalResponse getInvestProposalResponse(Integer proposalId){
        return investProposalResponseRepository.findByProposalId(proposalId).get();
    }

    public InvestProposalDetailResponse archivedDetail(InvestProposal proposal) {
        InvestProposalResponse response = proposal.getStatus() == 5
                ? investProposalResponseRepository.findByProposalId(proposal.getId()).orElse(null)
                : null;
        return InvestProposalDetailResponse.builder()
                .requestProposal(proposal)
                .responseProposal(response)
                .build();
    }
}
